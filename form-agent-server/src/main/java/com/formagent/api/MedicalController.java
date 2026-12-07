package com.formagent.api;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/medical")
public class MedicalController {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final ExtractionController ai;
    private final MedicalAccess access;
    private final MedicalPolicyController policy;
    private final DocumentStorage storage;
    public MedicalController(JdbcTemplate db,ObjectMapper mapper,ExtractionController ai,MedicalAccess access,MedicalPolicyController policy,DocumentStorage storage){this.db=db;this.mapper=mapper;this.ai=ai;this.access=access;this.policy=policy;this.storage=storage;}
    private ResponseStatusException err(HttpStatus status,String message){return new ResponseStatusException(status,message);}
    private String code(JsonNode body,String key){
        String value=body.path(key).asText("");
        if(!value.matches("[A-Za-z0-9_-]{1,64}"))throw err(HttpStatus.BAD_REQUEST,"Invalid "+key);
        return value;
    }
    private String required(JsonNode body,String key,int max){
        JsonNode n=body.path(key);
        if(!n.isTextual()||n.asText().isBlank()||n.asText().length()>max)throw err(HttpStatus.BAD_REQUEST,"Invalid "+key);
        return n.asText();
    }
    private UUID uuid(JsonNode body,String key){try{return UUID.fromString(required(body,key,36));}catch(IllegalArgumentException ex){throw err(HttpStatus.BAD_REQUEST,"Invalid "+key);}}
    private Map<String,Object> one(List<Map<String,Object>> rows){if(rows.isEmpty())throw err(HttpStatus.NOT_FOUND,"Record not found");return rows.getFirst();}
    private JsonNode json(Object raw){try{return mapper.readTree(String.valueOf(raw));}catch(Exception ex){throw new IllegalStateException("Invalid stored JSON",ex);}}
    @GetMapping("/projects")
    public List<Map<String,Object>> projects(){return access.projects();}
    @PostMapping("/projects")
    public Map<String,Object> project(@RequestBody JsonNode body){
        UUID id=UUID.randomUUID();
        try{db.update("INSERT INTO medical_project(id,code,name) VALUES(?,?,?)",id,code(body,"code"),required(body,"name",200));}
        catch(DataIntegrityViolationException ex){throw err(HttpStatus.CONFLICT,"Project code exists");}
        return Map.of("id",id);
    }
    @GetMapping("/projects/{id}/centers")
    public List<Map<String,Object>> centers(@PathVariable UUID id){return db.queryForList("SELECT id,code FROM medical_center WHERE project_id=? ORDER BY code",id);}
    @PostMapping("/projects/{id}/centers")
    public Map<String,Object> center(@PathVariable UUID id,@RequestBody JsonNode body){
        UUID center=UUID.randomUUID();
        try{db.update("INSERT INTO medical_center(id,project_id,code) VALUES(?,?,?)",center,id,code(body,"code"));}
        catch(DataIntegrityViolationException ex){throw err(HttpStatus.CONFLICT,"Invalid project or duplicate center");}
        return Map.of("id",center);
    }
    @GetMapping("/centers/{id}/subjects")
    public List<Map<String,Object>> subjects(@PathVariable UUID id){return db.queryForList("SELECT id,code FROM medical_subject WHERE center_id=? ORDER BY code",id);}
    @PostMapping("/centers/{id}/subjects")
    public Map<String,Object> subject(@PathVariable UUID id,@RequestBody JsonNode body){
        UUID subject=UUID.randomUUID();
        try{db.update("INSERT INTO medical_subject(id,center_id,code) VALUES(?,?,?)",subject,id,code(body,"code"));}
        catch(DataIntegrityViolationException ex){throw err(HttpStatus.CONFLICT,"Invalid center or duplicate subject");}
        return Map.of("id",subject);
    }
    @PostMapping("/reports")
    public Map<String,Object> analyze(@RequestBody JsonNode body){
        if(!body.path("syntheticConfirmed").asBoolean(false))throw err(HttpStatus.FORBIDDEN,"Synthetic data confirmation required");
        UUID subjectId=uuid(body,"subjectId");
        access.requireSubject(subjectId);
        policy.checkSubject(subjectId);
        String subject=one(db.queryForList("SELECT code FROM medical_subject WHERE id=?",subjectId)).get("code").toString();
        String text=body.path("documentText").asText("");
        String image=body.path("imageDataUri").asText("");
        if(MedicalInputScreen.hasIdentifiers(text))throw err(HttpStatus.FORBIDDEN,"Potential identifier; synthetic data only");
        if(text.length()>80000||image.length()>14_000_000||text.isBlank()==image.isBlank())throw err(HttpStatus.BAD_REQUEST,"Exactly one bounded source required");
        String hash;
        try{hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((image.isBlank()?text:image).getBytes(StandardCharsets.UTF_8)));}
        catch(Exception ex){throw new IllegalStateException(ex);}
        var existing=db.queryForList("SELECT id FROM medical_report WHERE subject_id=? AND source_hash=?",subjectId,hash);
        if(!existing.isEmpty())return report((UUID)existing.getFirst().get("id"));
        ObjectNode request=mapper.createObjectNode().put("subjectCode",subject).put("documentText",text).put("imageDataUri",image).put("syntheticConfirmed",true);
        var response=ai.internal("/v1/medical/analyze",request.toString());
        if(!response.getStatusCode().is2xxSuccessful())throw err(response.getStatusCode().value()==403?HttpStatus.FORBIDDEN:HttpStatus.BAD_GATEWAY,"Medical analysis rejected or unavailable; use synthetic data and verify model settings");
        JsonNode result=json(response.getBody());
        if(!result.path("observations").isArray()||!result.path("issues").isArray())throw err(HttpStatus.BAD_GATEWAY,"Invalid medical result");
        String reportCode=result.path("metadata").path("reportCode").path("value").asText(null);
        String observed=result.path("metadata").path("observedAt").path("value").asText(null);
        if(reportCode!=null&&reportCode.length()>128)reportCode=null;
        if(observed!=null&&observed.length()>80)observed=null;
        UUID id=UUID.randomUUID();
        storage.store(image.isBlank()?text:image);
        db.update("INSERT INTO medical_report(id,subject_id,report_code,observed_at,source_hash,source_blob_sha,status,analysis_json) VALUES(?,?,?,?,?,?,'REVIEW',CAST(? AS jsonb)) ON CONFLICT(subject_id,source_hash) DO NOTHING",id,subjectId,reportCode,observed,hash,hash,result.toString());
        UUID stored=(UUID)one(db.queryForList("SELECT id FROM medical_report WHERE subject_id=? AND source_hash=?",subjectId,hash)).get("id");
        return report(stored);
    }
    @GetMapping("/reports/{id}")
    public Map<String,Object> report(@PathVariable UUID id){
        var row=one(db.queryForList("SELECT id,subject_id,report_code,observed_at,status,analysis_json,review_json,revision,created_at FROM medical_report WHERE id=?",id));
        Map<String,Object> result=new LinkedHashMap<>(row);
        result.put("analysis",json(result.remove("analysis_json")));
        result.put("review",json(result.remove("review_json")));
        return result;
    }
    @GetMapping("/reports/{id}/source")
    public Map<String,Object> source(@PathVariable UUID id){
        var rows=db.queryForList("SELECT source_blob_sha FROM medical_report WHERE id=?",id);
        Object sourceHash=one(rows).get("source_blob_sha");
        if(sourceHash==null)throw err(HttpStatus.NOT_FOUND,"Source not available");
        String content=storage.read(sourceHash.toString());
        return Map.of("type",content.startsWith("data:")?"file":"text","content",content);
    }
    @PostMapping("/reports/{id}/approve")
    @Transactional
    public Map<String,Object> approve(@PathVariable UUID id,@RequestBody JsonNode body){
        one(db.queryForList("SELECT id FROM medical_report WHERE id=? FOR UPDATE",id));
        var report=report(id);
        if("APPROVED".equals(report.get("status")))return report;
        if(body.path("revision").asLong(0)!=((Number)report.get("revision")).longValue())throw err(HttpStatus.CONFLICT,"Report revision changed; reload");
        if(!body.path("confirmed").asBoolean(false))throw err(HttpStatus.BAD_REQUEST,"Explicit source verification required");
        JsonNode analysis=(JsonNode)report.get("analysis");
        if(!analysis.path("issues").isEmpty()||report.get("report_code")==null||report.get("observed_at")==null)
            throw err(HttpStatus.CONFLICT,"Report identity, type, time or subject not verified; correct source and re-analyze");
        JsonNode notes=body.path("notes");
        if(!notes.isObject())throw err(HttpStatus.BAD_REQUEST,"Row notes required");
        Set<String> expected=new HashSet<>();
        for(JsonNode row:analysis.path("observations")){
            String rid=row.path("rowId").asText();
            expected.add(rid);
            // Unknown concepts, units, and evidence mismatches must not become normalized data.
            for(JsonNode issue:row.path("issues")){
                if(!Set.of("verify_table_cell_association","verify_manual_source").contains(issue.asText()))
                    throw err(HttpStatus.CONFLICT,"Unresolved row quality issue: "+rid);
            }
            if(!row.path("issues").isEmpty())required(notes,rid,2000);
        }
        notes.fieldNames().forEachRemaining(k->{if(!expected.contains(k))throw err(HttpStatus.BAD_REQUEST,"Unknown row note");});
        ObjectNode review=mapper.createObjectNode().put("confirmed",true).put("reviewedAt",java.time.Instant.now().toString());
        review.set("notes",notes);
        try{db.update("UPDATE medical_report SET status='APPROVED',review_json=CAST(? AS jsonb) WHERE id=?",review.toString(),id);}
        catch(DataIntegrityViolationException ex){throw err(HttpStatus.CONFLICT,"Report number already approved for this subject");}
        return report(id);
    }
    @GetMapping("/subjects/{id}/reports")
    public List<Map<String,Object>> reports(@PathVariable UUID id){
        return db.queryForList("SELECT id,report_code,observed_at,status,created_at FROM medical_report WHERE subject_id=? ORDER BY created_at DESC LIMIT 200",id);
    }
    @GetMapping("/subjects/{id}/timeline")
    public List<Map<String,Object>> timeline(@PathVariable UUID id,@RequestParam(required=false) String concept,@RequestParam(defaultValue="all") String strategy,@RequestParam(required=false) String baseline,@RequestParam(defaultValue="7") int windowDays){
        if(!Set.of("all","latest","first","closest").contains(strategy))throw err(HttpStatus.BAD_REQUEST,"Unsupported time strategy");
        var rows=db.queryForList("SELECT id,report_code,observed_at,analysis_json FROM medical_report WHERE subject_id=? AND status='APPROVED' ORDER BY created_at,id LIMIT 1001",id);
        if(rows.size()>1000)throw err(HttpStatus.CONFLICT,"Timeline exceeds safe query limit; narrower query required");
        List<Map<String,Object>> observations=new ArrayList<>();
        for(var row:rows){
            JsonNode result=json(row.get("analysis_json"));
            for(JsonNode obs:result.path("observations")){
                if(concept!=null&&!concept.equals(obs.path("conceptCode").asText()))continue;
                if(obs.path("normalized").isNull()||obs.path("normalized").isMissingNode())continue;
                observations.add(Map.of("reportId",row.get("id"),"reportCode",row.get("report_code"),"observedAt",row.get("observed_at"),"observation",obs));
            }
        }
        // Restrict selection to identical ISO date precision and zone-free local times;
        // mixed precision/timezone values cannot safely be ordered without study timezone rules.
        if(!"all".equals(strategy)){
            if(concept==null||concept.isBlank())throw err(HttpStatus.BAD_REQUEST,"Concept required for time selection");
            if(observations.stream().anyMatch(v->!v.get("observedAt").toString().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}")))
                throw err(HttpStatus.CONFLICT,"Exact local timestamps required for first/latest");
        }
        observations.sort(Comparator.comparing(v->v.get("observedAt").toString()));
        if("all".equals(strategy)||observations.isEmpty())return observations;
        if("closest".equals(strategy)){
            if(windowDays<0||windowDays>3650||baseline==null||!baseline.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}"))
                throw err(HttpStatus.BAD_REQUEST,"Exact local baseline and window 0-3650 days required");
            java.time.LocalDateTime anchor;
            try{anchor=java.time.LocalDateTime.parse(baseline);}catch(java.time.DateTimeException ex){throw err(HttpStatus.BAD_REQUEST,"Invalid baseline");}
            java.util.function.ToLongFunction<Map<String,Object>> distance=v->Math.abs(java.time.Duration.between(anchor,java.time.LocalDateTime.parse(v.get("observedAt").toString())).getSeconds());
            long best=observations.stream().mapToLong(distance).min().orElse(Long.MAX_VALUE);
            if(best>windowDays*86400L)return List.of();
            return observations.stream().filter(v->distance.applyAsLong(v)==best).toList();
        }
        Object target=("latest".equals(strategy)?observations.getLast():observations.getFirst()).get("observedAt");
        // Return ties, never silently choose among same-time measurements.
        return observations.stream().filter(v->target.equals(v.get("observedAt"))).toList();
    }
}
