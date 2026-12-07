package com.formagent.api;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/medical/reports/{id}")
public class MedicalQualityController {
    private final MedicalController medical;
    private final ExtractionController ai;
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;
    private final MedicalPolicyController policy;
    public MedicalQualityController(MedicalController medical,ExtractionController ai,JdbcTemplate db,ObjectMapper mapper,PlatformTransactionManager tm,MedicalPolicyController policy){
        this.medical=medical;this.ai=ai;this.db=db;this.mapper=mapper;this.tx=new TransactionTemplate(tm);this.policy=policy;
    }
    private ResponseStatusException bad(String m){return new ResponseStatusException(HttpStatus.BAD_REQUEST,m);}
    private ResponseStatusException conflict(String m){return new ResponseStatusException(HttpStatus.CONFLICT,m);}
    private JsonNode call(String path,JsonNode body){
        var r=ai.internal(path,body.toString());
        if(!r.getStatusCode().is2xxSuccessful())throw new ResponseStatusException(HttpStatus.valueOf(r.getStatusCode().value()),"Medical quality request rejected");
        try{return mapper.readTree(r.getBody());}catch(Exception ex){throw new IllegalStateException(ex);}
    }
    private String text(JsonNode b,String k,int max,boolean empty){
        JsonNode v=b.path(k);
        if(!v.isTextual()||v.asText().length()>max||(!empty&&v.asText().isBlank()))throw bad("Invalid "+k);
        return v.asText();
    }
    private JsonNode findRow(JsonNode a,String rowId){
        for(JsonNode row:a.path("observations"))if(rowId.equals(row.path("rowId").asText()))return row;
        throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Unknown medical row");
    }
    private ObjectNode pageRequest(UUID id,JsonNode b){
        int page=b.path("page").asInt(0);
        if(page<1||page>100)throw bad("Invalid page");
        String source=medical.source(id).get("content").toString();
        if(!source.startsWith("data:"))throw bad("Text source has no image page");
        return mapper.createObjectNode().put("source",source).put("page",page);
    }
    @PostMapping("/page")
    public JsonNode page(@PathVariable UUID id,@RequestBody JsonNode b){
        return call("/v1/medical/page",pageRequest(id,b));
    }
    @PostMapping("/rows/{rowId}/crop-review")
    public JsonNode visual(@PathVariable UUID id,@PathVariable String rowId,@RequestBody JsonNode b){
        if(!b.path("confirmed").asBoolean(false))throw bad("Confirm synthetic paid review");
        var report=medical.report(id);
        if(!"REVIEW".equals(report.get("status")))throw conflict("Report not pending review");
        policy.checkSubject((UUID)report.get("subject_id"));
        JsonNode row=findRow((JsonNode)report.get("analysis"),rowId);
        ObjectNode request=pageRequest(id,b);request.set("roi",b.path("roi"));
        request.put("fieldName",row.path("name").asText()).put("confirmed",true);
        JsonNode result=call("/v1/medical/crop-review",request);
        db.update("INSERT INTO medical_visual_review(id,report_id,row_id,result_json) VALUES(?,?,?,CAST(? AS jsonb))",UUID.randomUUID(),id,rowId,result.toString());
        return result;
    }
    @GetMapping("/quality-history")
    public Map<String,Object> history(@PathVariable UUID id){
        medical.report(id);
        return Map.of("corrections",db.queryForList("SELECT row_id,revision,before_json::text,after_json::text,reason,created_at FROM medical_row_correction WHERE report_id=? ORDER BY revision",id),
            "visualReviews",db.queryForList("SELECT row_id,result_json::text,created_at FROM medical_visual_review WHERE report_id=? ORDER BY created_at",id));
    }
    @PostMapping("/rows/{rowId}/correct")
    public Map<String,Object> correct(@PathVariable UUID id,@PathVariable String rowId,@RequestBody JsonNode b){
        if(!b.path("confirmed").asBoolean(false))throw bad("Confirm manual source verification");
        long revision=b.path("revision").asLong(-1);
        if(revision<0)throw bad("Revision required");
        String reason=text(b,"reason",2000,false);
        String reference=text(b,"reference",500,true),flag=text(b,"flag",100,true);
        ObjectNode request=mapper.createObjectNode();
        for(String k:List.of("name","rawValue","rawUnit","specimen"))request.put(k,text(b,k,k.equals("rawValue")?500:k.equals("name")?200:100,k.equals("rawValue")||k.equals("rawUnit")));
        // Local deterministic normalization, before taking row lock; never a model call.
        JsonNode normalized=call("/v1/medical/normalize",request);
        if(!normalized.path("issues").isArray())throw conflict("Invalid normalization result");
        return tx.execute(status->{
            db.queryForList("SELECT id FROM medical_report WHERE id=? FOR UPDATE",id);
            var report=medical.report(id);
            if(!"REVIEW".equals(report.get("status"))||((Number)report.get("revision")).longValue()!=revision)throw conflict("Report changed or approved");
            ObjectNode analysis=(ObjectNode)((JsonNode)report.get("analysis")).deepCopy();
            if(!"laboratory".equals(analysis.path("documentType").asText())||!analysis.path("issues").isEmpty())throw conflict("Resolve report-level identity/layout issues first");
            JsonNode old=findRow(analysis,rowId);
            // Evidence remains the original OCR block(s); manual correction is not represented as OCR output.
            if(!old.path("evidenceBlockIds").isArray()||old.path("evidenceBlockIds").isEmpty())throw conflict("No original evidence to verify");
            Set<String> ids=new HashSet<>();for(JsonNode e:analysis.path("evidence"))ids.add(e.path("id").asText());
            for(JsonNode e:old.path("evidenceBlockIds"))if(!ids.contains(e.asText()))throw conflict("Invalid source evidence");
            ObjectNode revised=(ObjectNode)old.deepCopy();
            revised.setAll(request);revised.setAll((ObjectNode)normalized);revised.put("reference",reference).put("flag",flag);
            revised.remove("tableRow");revised.put("manuallyCorrected",true);
            // Corrected value may differ from OCR; human verification is mandatory and logged.
            ArrayNode issues=(ArrayNode)revised.path("issues");issues.add("verify_manual_source");
            String specimen=analysis.path("metadata").path("specimen").path("value").asText("");
            if(Set.of("serum","plasma","urine","whole_blood").contains(specimen)&&!specimen.equals(revised.path("specimen").asText()))issues.add("specimen_conflict");
            if("unknown".equals(revised.path("specimen").asText()))issues.add("specimen_unverified");
            ArrayNode rows=(ArrayNode)analysis.path("observations");
            for(int i=0;i<rows.size();i++)if(rowId.equals(rows.get(i).path("rowId").asText()))rows.set(i,revised);
            // Recompute duplicates across the entire report, not only corrected row.
            Map<String,Integer> counts=new HashMap<>();
            for(JsonNode r:rows)if(r.path("conceptCode").isTextual())counts.merge(r.path("conceptCode").asText()+"|"+r.path("specimen").asText(),1,Integer::sum);
            for(JsonNode r:rows){
                ArrayNode a=(ArrayNode)r.path("issues");
                for(int i=a.size()-1;i>=0;i--)if("duplicate_concept_in_report".equals(a.get(i).asText()))a.remove(i);
                if(counts.getOrDefault(r.path("conceptCode").asText()+"|"+r.path("specimen").asText(),0)>1)a.add("duplicate_concept_in_report");
            }
            db.update("INSERT INTO medical_row_correction(id,report_id,row_id,revision,before_json,after_json,reason) VALUES(?,?,?,?,CAST(? AS jsonb),CAST(? AS jsonb),?)",UUID.randomUUID(),id,rowId,revision+1,old.toString(),revised.toString(),reason);
            db.update("UPDATE medical_report SET analysis_json=CAST(? AS jsonb),revision=revision+1 WHERE id=?",analysis.toString(),id);
            return medical.report(id);
        });
    }
}
