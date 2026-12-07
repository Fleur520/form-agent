package com.formagent.api;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.concurrent.*;
import jakarta.annotation.PreDestroy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.core.env.Environment;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/medical/batches")
public class MedicalBatchController {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final MedicalController medical;
    private final MedicalAccess access;
    private final MedicalPolicyController policy;
    private final ExecutorService pool=Executors.newFixedThreadPool(2);
    private final Semaphore slots=new Semaphore(2);
    private final boolean enabled;
    private record Claim(UUID id, UUID subject, long fence, String source){}
    public MedicalBatchController(JdbcTemplate db,ObjectMapper mapper,MedicalController medical,Environment env,MedicalAccess access,MedicalPolicyController policy){
        this.db=db;this.mapper=mapper;this.medical=medical;this.access=access;this.policy=policy;this.enabled=env.getProperty("formagent.worker.enabled",Boolean.class,true);
    }
    private ResponseStatusException bad(String m){return new ResponseStatusException(HttpStatus.BAD_REQUEST,m);}
    @PostMapping
    @Transactional
    public Map<String,Object> create(@RequestBody JsonNode body){
        if(!body.path("syntheticConfirmed").asBoolean(false))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Synthetic data only");
        UUID subject,batch;
        try{subject=UUID.fromString(body.path("subjectId").asText());batch=UUID.fromString(body.path("batchId").asText());}catch(Exception e){throw bad("Subject and batch UUID required");}
        access.requireSubject(subject);
        policy.checkSubject(subject);
        JsonNode sources=body.path("sources");
        if(!sources.isArray()||sources.isEmpty()||sources.size()>10)throw bad("1-10 sources per batch");
        long total=0;
        for(JsonNode src:sources){
            if(!src.isObject())throw bad("Source object required");
            var keys=src.fieldNames();while(keys.hasNext())if(!Set.of("documentText","imageDataUri").contains(keys.next()))throw bad("Unexpected source field");
            if((src.has("documentText")&&!src.path("documentText").isTextual())||(src.has("imageDataUri")&&!src.path("imageDataUri").isTextual()))throw bad("Source fields must be strings");
            String text=src.path("documentText").asText(""), image=src.path("imageDataUri").asText("");
            total+=text.length()+image.length();
            if(text.length()>80000||image.length()>14_000_000||total>14_500_000||text.isBlank()==image.isBlank())throw bad("Invalid batch source or total size");
            if(MedicalInputScreen.hasIdentifiers(text))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Potential identifier; synthetic data only");
        }
        if(db.queryForObject("SELECT count(*) FROM medical_subject WHERE id=?",Long.class,subject)!=1L)throw bad("Unknown subject");
        if(db.update("INSERT INTO medical_batch(id,subject_id) VALUES(?,?) ON CONFLICT DO NOTHING",batch,subject)!=1){
            var existing=get(batch);
            if(!subject.equals(existing.get("subject_id")))throw bad("Batch identity conflict");
            if(db.queryForObject("SELECT count(*) FROM medical_batch_item WHERE batch_id=? AND source_purged_at IS NOT NULL",Long.class,batch)>0)throw new ResponseStatusException(HttpStatus.CONFLICT,"Batch payload retention expired; use a new batch ID");
            var stored=db.queryForList("SELECT source_json::text AS source FROM medical_batch_item WHERE batch_id=? ORDER BY ordinal",batch);
            if(stored.size()!=sources.size())throw bad("Batch content conflict");
            for(int i=0;i<stored.size();i++)try{if(!mapper.readTree(stored.get(i).get("source").toString()).equals(sources.get(i)))throw bad("Batch content conflict");}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException(e);}
            return existing;
        }
        for(int i=0;i<sources.size();i++)db.update("INSERT INTO medical_batch_item(id,batch_id,ordinal,source_json,status) VALUES(?,?,?,CAST(? AS jsonb),'PENDING')",UUID.randomUUID(),batch,i,sources.get(i).toString());
        return get(batch);
    }
    @GetMapping("/{id}")
    public Map<String,Object> get(@PathVariable UUID id){
        var r=db.queryForList("SELECT id,subject_id,created_at FROM medical_batch WHERE id=?",id);
        if(r.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var result=new LinkedHashMap<>(r.getFirst());
        result.put("items",db.queryForList("SELECT id,ordinal,status,report_id,error,source_purged_at FROM medical_batch_item WHERE batch_id=? ORDER BY ordinal",id));
        var lineage=db.queryForList("SELECT parent_report_id,groups_json::text AS groups_json FROM medical_split_lineage WHERE batch_id=?",id);
        if(!lineage.isEmpty())result.put("splitLineage",lineage.getFirst());
        return result;
    }
    @GetMapping("/subjects/{id}")
    public List<Map<String,Object>> list(@PathVariable UUID id){
        return db.queryForList("SELECT id,created_at FROM medical_batch WHERE subject_id=? ORDER BY created_at DESC LIMIT 100",id);
    }
    @Scheduled(fixedDelay=1000)
    public void poll(){
        if(!enabled)return;
        db.update("UPDATE medical_batch_item SET status='FAILED',error='Lease expired; possible model charge; submit new batch explicitly',lease_until=NULL WHERE status='RUNNING' AND lease_until<now()");
        while(slots.tryAcquire()){
            boolean handed=false;
            try{
                var rows=db.query("""
                    WITH candidate AS (SELECT id FROM medical_batch_item WHERE status='PENDING' ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED),
                    claimed AS (UPDATE medical_batch_item i SET status='RUNNING',fence=fence+1,lease_until=now()+interval '20 minutes'
                      FROM candidate c WHERE i.id=c.id RETURNING i.id,i.batch_id,i.fence,i.source_json)
                    SELECT c.id,b.subject_id,c.fence,c.source_json::text FROM claimed c JOIN medical_batch b ON b.id=c.batch_id
                    """,(r,i)->new Claim(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getLong(3),r.getString(4)));
                if(rows.isEmpty())return;
                Claim claim=rows.getFirst();pool.execute(()->{try{execute(claim);}finally{slots.release();}});handed=true;
            }finally{if(!handed)slots.release();}
        }
    }
    private void execute(Claim c){
        try{
            JsonNode src=mapper.readTree(c.source());
            ObjectNode request=mapper.createObjectNode().put("subjectId",c.subject().toString()).put("syntheticConfirmed",true)
                .put("documentText",src.path("documentText").asText("")).put("imageDataUri",src.path("imageDataUri").asText(""));
            var r=medical.analyze(request);
            db.update("UPDATE medical_batch_item SET status='DONE',report_id=?,lease_until=NULL WHERE id=? AND status='RUNNING' AND fence=? AND lease_until>now()",r.get("id"),c.id(),c.fence());
        }catch(Exception e){
            db.update("UPDATE medical_batch_item SET status='FAILED',error='Analysis failed; verify source and model settings',lease_until=NULL WHERE id=? AND status='RUNNING' AND fence=? AND lease_until>now()",c.id(),c.fence());
        }
    }
    @PreDestroy public void close(){pool.shutdownNow();}
}
