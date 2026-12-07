package com.formagent.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import java.util.UUID;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="formagent.worker.enabled", havingValue="true", matchIfMissing=true)
public class ExtractionWorker {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final ExtractionController ai;
    private final WorkflowController workflow;
    private final ExecutorService pool;
    private final Semaphore slots;
    private record Claim(UUID id, UUID formId, long fence, String input) {}

    public ExtractionWorker(JdbcTemplate db, ObjectMapper mapper, ExtractionController ai,
                            WorkflowController workflow,
                            @Value("${formagent.worker.concurrency:2}") int concurrency) {
        this.db=db; this.mapper=mapper; this.ai=ai; this.workflow=workflow;
        int n=Math.max(1,Math.min(8,concurrency));
        pool=Executors.newFixedThreadPool(n);
        slots=new Semaphore(n);
    }

    @Scheduled(fixedDelayString="${formagent.worker.poll-ms:1000}")
    public void poll() {
        // A crashed or expired paid call is ambiguous: fail closed rather than auto-charge again.
        db.update("""
            UPDATE extraction_task SET status='FAILED', result_json=CAST(? AS jsonb),
              updated_at=now(), lease_until=NULL
            WHERE status='RUNNING' AND
              (lease_until<now() OR (lease_until IS NULL AND updated_at<now()-interval '30 minutes'))
            """, "{\"error\":\"Execution lease expired; review cost before creating a new task\"}");
        while(slots.tryAcquire()) {
            boolean handedOff=false;
            try {
                var claims=db.query("""
                    WITH candidate AS (
                      SELECT id FROM extraction_task WHERE status='PENDING'
                      ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                    )
                    UPDATE extraction_task t SET status='RUNNING',attempts=t.attempts+1,
                      fence=t.fence+1,lease_until=now()+interval '20 minutes',updated_at=now()
                    FROM candidate c WHERE t.id=c.id
                    RETURNING t.id,t.form_version_id,t.fence,t.input_json::text
                    """,(r,i)->new Claim(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getLong(3),r.getString(4)));
                if(claims.isEmpty()) return;
                Claim claim=claims.getFirst();
                pool.execute(()->{try{execute(claim);}finally{slots.release();}});
                handedOff=true;
            } finally {if(!handedOff)slots.release();}
        }
    }
    private void execute(Claim claim) {
        long begin=System.nanoTime();
        try {
            JsonNode schema=(JsonNode)workflow.form(claim.formId()).get("schema");
            JsonNode input=workflow.hydrateInput(mapper.readTree(claim.input()));
            ObjectNode request=mapper.createObjectNode();
            request.set("fields",schema.path("fields"));
            request.put("domain",schema.path("domain").asText(""));
            request.put("extraction_rules",schema.path("extractionRules").asText(""));
            request.put("document_text",input.path("documentText").asText(""));
            if(!input.path("imageDataUri").asText("").isBlank())request.set("image_data_uri",input.path("imageDataUri"));
            // A validated result receipt and REVIEW transition share a single database transaction.
            var response=ai.extract(request.toString());
            if(!response.getStatusCode().is2xxSuccessful())throw new IllegalStateException("Upstream rejected request");
            JsonNode result=mapper.readTree(response.getBody());
            if(!(result instanceof ObjectNode obj)||!result.path("draft").isObject()||!result.path("evidence").isArray())
                throw new IllegalStateException("Invalid AI response");
            obj.put("workerDurationMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-begin));
            checkpointAndFinish(claim,obj);
        }catch(Exception ex){
            ObjectNode error=mapper.createObjectNode().put("error","Extraction failed; inspect service and model configuration before retrying");
            error.put("workerDurationMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-begin));
            finish(claim,"FAILED",error.toString());
        }
    }
    private void checkpointAndFinish(Claim c,ObjectNode result){
        // One atomic SQL statement: record the completed stage and publish it to REVIEW together.
        // If the lease has expired, no result or receipt is published.
        db.update("""
            WITH finished AS (
              UPDATE extraction_task SET status='REVIEW',result_json=CAST(? AS jsonb),updated_at=now(),lease_until=NULL
              WHERE id=? AND status='RUNNING' AND fence=? AND lease_until>now()
              RETURNING id,fence,result_json
            )
            INSERT INTO task_result_checkpoint(task_id,fence,artifact_version,result_json)
            SELECT id,fence,?,result_json FROM finished
            ON CONFLICT(task_id,fence) DO NOTHING
            """,result.toString(),c.id(),c.fence(),result.path("metrics").path("promptVersion").asText("unknown"));
    }
    private void finish(Claim c,String status,String result){
        // A late worker cannot overwrite an expired/reassigned task.
        db.update("""
            UPDATE extraction_task SET status=?,result_json=CAST(? AS jsonb),updated_at=now(),lease_until=NULL
            WHERE id=? AND status='RUNNING' AND fence=? AND lease_until>now()
            """,status,result,c.id(),c.fence());
    }
    @PreDestroy public void close(){pool.shutdownNow();}
}
