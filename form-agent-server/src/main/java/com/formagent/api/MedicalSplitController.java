package com.formagent.api;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/medical/reports/{id}")
public class MedicalSplitController {
    private final MedicalController medical;private final MedicalBatchController batches;private final ExtractionController ai;private final JdbcTemplate db;private final ObjectMapper mapper;
    public MedicalSplitController(MedicalController medical,MedicalBatchController batches,ExtractionController ai,JdbcTemplate db,ObjectMapper mapper){this.medical=medical;this.batches=batches;this.ai=ai;this.db=db;this.mapper=mapper;}
    @PostMapping("/split-batch")
    @Transactional
    public Map<String,Object> split(@PathVariable UUID id,@RequestBody JsonNode body){
        if(!body.path("confirmed").asBoolean(false)||!body.path("syntheticConfirmed").asBoolean(false))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Confirm page grouping and synthetic data");
        var parent=medical.report(id);
        if(!"REVIEW".equals(parent.get("status")))throw new ResponseStatusException(HttpStatus.CONFLICT,"Only pending reports may be split");
        JsonNode groups=body.path("groups");
        if(!groups.isArray()||groups.isEmpty()||groups.size()>10)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"1-10 groups required");
        Set<Integer> seen=new HashSet<>();
        for(JsonNode group:groups){
            if(!group.isArray()||group.isEmpty()||group.size()>100)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid group");
            int previous=0;
            for(JsonNode p:group){
                if(!p.isIntegralNumber()||p.asLong()<1||p.asLong()>100||!seen.add(p.asInt())||(previous>0&&p.asInt()!=previous+1))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Disjoint contiguous page groups required");
                previous=p.asInt();
            }
        }
        String source=medical.source(id).get("content").toString();
        ObjectNode request=mapper.createObjectNode().put("source",source);request.set("groups",groups);
        var response=ai.internal("/v1/medical/split",request.toString());
        if(!response.getStatusCode().is2xxSuccessful())throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"PDF split failed");
        JsonNode parts;
        try{parts=mapper.readTree(response.getBody()).path("parts");}catch(Exception ex){throw new IllegalStateException(ex);}
        if(!parts.isArray()||parts.size()!=groups.size())throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Invalid split result");
        UUID batch=UUID.randomUUID();
        ObjectNode b=mapper.createObjectNode().put("batchId",batch.toString()).put("subjectId",parent.get("subject_id").toString()).put("syntheticConfirmed",true);
        ArrayNode sources=b.putArray("sources");
        for(int i=0;i<parts.size();i++){
            if(!groups.get(i).equals(parts.get(i).path("pages")))throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Invalid split page lineage");
            sources.addObject().put("imageDataUri",parts.get(i).path("imageDataUri").asText(""));
        }
        var result=batches.create(b);
        db.update("INSERT INTO medical_split_lineage(batch_id,parent_report_id,groups_json) VALUES(?,?,CAST(? AS jsonb))",batch,id,groups.toString());
        return batches.get(batch);
    }
}
