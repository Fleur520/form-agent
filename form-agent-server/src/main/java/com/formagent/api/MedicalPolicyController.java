package com.formagent.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/medical/projects/{id}/policy")
public class MedicalPolicyController {
    private final JdbcTemplate db;private final boolean auth,live;
    public MedicalPolicyController(JdbcTemplate db,Environment env){
        this.db=db;auth=env.getProperty("formagent.auth.enabled",Boolean.class,false);
        live="live".equals(env.getProperty("formagent.auth.model-mode","mock"));
    }
    private void guard(UUID id){
        if(!auth)throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Enable authentication");
        if(db.queryForObject("SELECT count(*) FROM medical_project WHERE id=?",Long.class,id)!=1L)throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
    public void checkSubject(UUID subject){
        if(!live)return;
        if(db.queryForObject("""
            SELECT count(*) FROM medical_subject s JOIN medical_center c ON c.id=s.center_id
            JOIN medical_project_policy p ON p.project_id=c.project_id
            WHERE s.id=? AND p.cloud_allowed AND p.valid_until>now()
            """,Long.class,subject)!=1L)throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Project synthetic cloud authorization missing or expired");
    }
    @GetMapping
    public Map<String,Object> get(@PathVariable UUID id){
        guard(id);
        var rows=db.queryForList("SELECT cloud_allowed,valid_until,purpose,batch_retention_days,updated_at FROM medical_project_policy WHERE project_id=?",id);
        if(rows.isEmpty())return Map.of("cloud_allowed",false,"purpose","","batch_retention_days",30);
        return rows.getFirst();
    }
    @PutMapping
    public Map<String,Object> set(@PathVariable UUID id,@RequestBody JsonNode b){
        guard(id);
        if(!b.path("cloudAllowed").isBoolean()||!b.path("batchRetentionDays").isIntegralNumber())throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Explicit policy required");
        boolean allowed=b.path("cloudAllowed").asBoolean();
        int days=b.path("batchRetentionDays").asInt();
        String purpose=b.path("purpose").asText("");
        if(days<1||days>365||purpose.isBlank()||purpose.length()>200)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid retention or purpose");
        OffsetDateTime expiry=null;
        if(allowed){
            if(!b.path("syntheticOnlyConfirmed").asBoolean(false))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Synthetic-only authorization required");
            try{expiry=OffsetDateTime.parse(b.path("validUntil").asText());}catch(Exception e){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Offset timestamp required");}
            Instant now=Instant.now();
            if(!expiry.toInstant().isAfter(now)||expiry.toInstant().isAfter(now.plus(90,java.time.temporal.ChronoUnit.DAYS)))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Expiry must be within 90 days");
        }
        db.update("""
            INSERT INTO medical_project_policy(project_id,cloud_allowed,valid_until,purpose,batch_retention_days)
            VALUES(?,?,?,?,?) ON CONFLICT(project_id) DO UPDATE SET cloud_allowed=excluded.cloud_allowed,
              valid_until=excluded.valid_until,purpose=excluded.purpose,batch_retention_days=excluded.batch_retention_days,updated_at=now()
            """,id,allowed,expiry,purpose,days);
        return get(id);
    }
    @GetMapping("/retention-preview")
    public Map<String,Object> preview(@PathVariable UUID id){
        guard(id);
        return Map.of("eligibleBatchCopies",db.queryForObject("SELECT count(*) "+eligible(),Long.class,id),
            "scope","terminal batch payload copies only; approved reports, source originals, audit and CRF retained");
    }
    private String eligible(){return """
        FROM medical_batch_item i JOIN medical_batch b ON b.id=i.batch_id JOIN medical_subject s ON s.id=b.subject_id
        JOIN medical_center c ON c.id=s.center_id JOIN medical_project_policy p ON p.project_id=c.project_id
        WHERE c.project_id=? AND i.status IN ('DONE','FAILED') AND i.source_purged_at IS NULL
          AND i.created_at<now()-p.batch_retention_days*interval '1 day'
        """;}
    @PostMapping("/purge-batch-copies")
    @Transactional
    public Map<String,Object> purge(@PathVariable UUID id,@RequestBody JsonNode b){
        guard(id);
        if(!b.path("confirmed").asBoolean(false))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Explicit deletion confirmation required");
        int n=db.update("UPDATE medical_batch_item SET source_json='{}'::jsonb,source_purged_at=now() WHERE source_purged_at IS NULL AND id IN (SELECT i.id "+eligible()+")",id);
        return Map.of("purged",n);
    }
}
