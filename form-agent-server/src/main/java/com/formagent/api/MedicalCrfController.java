package com.formagent.api;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.time.*;
import java.math.BigDecimal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/medical")
public class MedicalCrfController {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final WorkflowController forms;
    private final MedicalController medical;
    public MedicalCrfController(JdbcTemplate db,ObjectMapper mapper,WorkflowController forms,MedicalController medical){
        this.db=db;this.mapper=mapper;this.forms=forms;this.medical=medical;
    }
    private ResponseStatusException bad(String m){return new ResponseStatusException(HttpStatus.BAD_REQUEST,m);}
    private ResponseStatusException conflict(String m){return new ResponseStatusException(HttpStatus.CONFLICT,m);}
    private Map<String,Object> one(List<Map<String,Object>> r){if(r.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND);return r.getFirst();}
    private UUID uuid(JsonNode b,String k){try{return UUID.fromString(b.path(k).asText());}catch(Exception e){throw bad("Invalid "+k);}}
    private JsonNode parse(Object o){try{return mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(String.valueOf(o));}catch(Exception e){throw new IllegalStateException(e);}}
    @PostMapping("/subjects/{id}/visits")
    public Map<String,Object> createVisit(@PathVariable UUID id,@RequestBody JsonNode b){
        String code=b.path("code").asText();
        if(!code.matches("[A-Za-z0-9_-]{1,64}"))throw bad("Invalid visit code");
        LocalDateTime anchor;
        try{anchor=LocalDateTime.parse(b.path("anchorAt").asText());}catch(Exception e){throw bad("ISO local visit timestamp required");}
        if(!b.path("anchorAt").asText().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}")||anchor.getNano()!=0)throw bad("Second precision required");
        UUID visit=UUID.randomUUID();
        if(db.update("INSERT INTO medical_visit(id,subject_id,code,anchor_at) VALUES(?,?,?,?) ON CONFLICT(subject_id,code) DO NOTHING",visit,id,code,anchor)!=1)throw conflict("Visit already exists");
        return Map.of("id",visit);
    }
    @GetMapping("/subjects/{id}/visits")
    public List<Map<String,Object>> visits(@PathVariable UUID id){
        return db.queryForList("SELECT id,code,to_char(anchor_at,'YYYY-MM-DD\"T\"HH24:MI:SS') AS anchor_at FROM medical_visit WHERE subject_id=? ORDER BY anchor_at,code",id);
    }
    @PostMapping("/visits/{id}/crfs")
    public Map<String,Object> materialize(@PathVariable UUID id,@RequestBody JsonNode b){
        UUID version=uuid(b,"formVersionId");
        int days=b.path("windowDays").asInt(7);
        if(days<0||days>3650)throw bad("Invalid window");
        var visit=one(db.queryForList("SELECT subject_id,to_char(anchor_at,'YYYY-MM-DD\"T\"HH24:MI:SS') AS anchor FROM medical_visit WHERE id=?",id));
        UUID subject=(UUID)visit.get("subject_id");
        String anchor=visit.get("anchor").toString();
        JsonNode schema=(JsonNode)forms.form(version).get("schema");
        if(!"medical".equalsIgnoreCase(schema.path("domain").asText()))throw bad("Publish a medical domain form first");
        var existing=db.queryForList("SELECT id FROM medical_crf WHERE visit_id=? AND form_version_id=?",id,version);
        if(!existing.isEmpty()){
            var old=get((UUID)existing.getFirst().get("id"));
            JsonNode snap=(JsonNode)old.get("snapshot");
            if(snap.path("windowDays").asInt()!=days||!snap.path("reportId").asText("").equals(b.path("reportId").asText("")))throw conflict("Existing snapshot uses different selection parameters; discard pending snapshot first");
            return old;
        }
        ObjectNode snapshot=mapper.createObjectNode();
        snapshot.set("schema",schema);snapshot.put("anchorAt",anchor);snapshot.put("windowDays",days);
        ObjectNode fields=snapshot.putObject("fields");
        // Optional explicit same-report constraint. Otherwise each field is selected independently.
        UUID reportId=b.path("reportId").isTextual()?uuid(b,"reportId"):null;
        if(reportId!=null){
            var report=medical.report(reportId);
            if(!subject.equals(report.get("subject_id"))||!"APPROVED".equals(report.get("status")))throw conflict("Report not approved for this subject");
            snapshot.put("reportId",reportId.toString());
        }
        var all=medical.timeline(subject,null,"all",null,7);
        if(all.size()>30000)throw conflict("Too many observations");
        for(JsonNode field:schema.path("fields")){
            String code=field.path("code").asText(), concept=field.path("medicalConcept").asText(), mode=field.path("medicalValue").asText("quantity");
            if(mode.isBlank())mode="quantity";
            ObjectNode out=fields.putObject(code);
            out.putNull("value");out.put("required",field.path("required").asBoolean());
            if(concept.isBlank()||"table".equals(field.path("type").asText())){out.put("status","unmapped");continue;}
            if(!"quantity".equals(mode)&&!Set.of("string","enum").contains(field.path("type").asText())){out.put("status","mapping_requires_text_field");continue;}
            final UUID chosenReport=reportId;
            List<Map<String,Object>> candidates=new ArrayList<>();
            long best=Long.MAX_VALUE;
            boolean invalidTime=false;
            for(var entry:all){
                JsonNode obs=(JsonNode)entry.get("observation");
                if(!concept.equals(obs.path("conceptCode").asText())||(chosenReport!=null&&!chosenReport.equals(entry.get("reportId"))))continue;
                String time=entry.get("observedAt").toString();
                if(!time.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}")){invalidTime=true;continue;}
                long distance=Math.abs(Duration.between(LocalDateTime.parse(anchor),LocalDateTime.parse(time)).getSeconds());
                if(distance>days*86400L)continue;
                if(distance<best){best=distance;candidates.clear();}
                if(distance==best)candidates.add(entry);
            }
            if(candidates.size()>100){out.put("status","too_many_candidates");continue;}
            out.set("candidates",mapper.valueToTree(candidates));
            if(invalidTime){out.put("status","ambiguous_time");continue;}
            if(candidates.size()!=1){out.put("status",candidates.isEmpty()?"missing":"ambiguous");continue;}
            var selected=candidates.getFirst();
            JsonNode obs=(JsonNode)selected.get("observation"), n=obs.path("normalized");
            out.set("source",mapper.valueToTree(selected));
            String value=null;
            if("quantity".equals(mode)&&"quantity".equals(n.path("kind").asText())){
                // Comparators are not exact measurements. Preserve source semantics, do not flatten.
                if(!"=".equals(n.path("comparator").asText())){out.put("status","comparator_requires_explicit_mapping");continue;}
                if(!field.path("unit").asText("").equals(n.path("unit").asText(""))){out.put("status","unit_mismatch");continue;}
                value=n.path("value").asText(null);
            }else if("comparator".equals(mode)&&"quantity".equals(n.path("kind").asText()))value=n.path("comparator").asText(null);
            else if("unit".equals(mode))value=n.path("unit").asText(null);
            else if("raw".equals(mode))value=obs.path("rawValue").asText(null);
            else if("qualitative".equals(mode)&&Set.of("qualitative","semiquantitative").contains(n.path("kind").asText()))value=n.path("value").asText(null);
            if(value==null||value.isBlank()){out.put("status","unsupported_value");continue;}
            try{
                switch(field.path("type").asText()){
                    case "decimal" -> out.put("value",new BigDecimal(value));
                    case "integer" -> out.put("value",new BigDecimal(value).toBigIntegerExact());
                    case "date" -> out.put("value",LocalDate.parse(value).toString());
                    case "enum" -> {boolean match=false;for(JsonNode option:field.path("options"))if(value.equals(option.asText()))match=true;if(!match)throw new IllegalArgumentException();out.put("value",value);}
                    case "string" -> out.put("value",value);
                    default -> throw new IllegalArgumentException();
                }
                out.put("status","found");
            }catch(RuntimeException ex){out.putNull("value");out.put("status","type_mismatch");}
        }
        UUID crf=UUID.randomUUID();
        db.update("INSERT INTO medical_crf(id,visit_id,form_version_id,snapshot,status) VALUES(?,?,?,CAST(? AS jsonb),'REVIEW') ON CONFLICT(visit_id,form_version_id) DO NOTHING",crf,id,version,snapshot.toString());
        var stored=get((UUID)one(db.queryForList("SELECT id FROM medical_crf WHERE visit_id=? AND form_version_id=?",id,version)).get("id"));
        JsonNode saved=(JsonNode)stored.get("snapshot");
        if(saved.path("windowDays").asInt()!=days||!saved.path("reportId").asText("").equals(b.path("reportId").asText("")))throw conflict("Concurrent snapshot uses different parameters");
        return stored;
    }
    @GetMapping("/visits/{id}/crfs")
    public List<Map<String,Object>> list(@PathVariable UUID id){
        return db.queryForList("SELECT id,form_version_id,status,created_at FROM medical_crf WHERE visit_id=? ORDER BY created_at",id);
    }
    @GetMapping("/crfs/{id}")
    public Map<String,Object> get(@PathVariable UUID id){
        var r=new LinkedHashMap<>(one(db.queryForList("SELECT * FROM medical_crf WHERE id=?",id)));
        r.put("snapshot",parse(r.remove("snapshot")));return r;
    }
    @PostMapping("/crfs/{id}/approve")
    @Transactional
    public Map<String,Object> approve(@PathVariable UUID id,@RequestBody JsonNode b){
        one(db.queryForList("SELECT id FROM medical_crf WHERE id=? FOR UPDATE",id));
        var record=get(id);
        if(!b.path("confirmed").asBoolean(false))throw bad("Confirm source review");
        if("APPROVED".equals(record.get("status")))return record;
        JsonNode fields=((JsonNode)record.get("snapshot")).path("fields");
        for(JsonNode field:fields){
            String status=field.path("status").asText();
            // Only an optional, truly missing field may be empty. All ambiguous or incompatible fields block.
            if(!"found".equals(status)&&!("missing".equals(status)&&!field.path("required").asBoolean()))
                throw conflict("Unresolved CRF mapping");
        }
        db.update("UPDATE medical_crf SET status='APPROVED',approved_at=now() WHERE id=?",id);
        return get(id);
    }
    @DeleteMapping("/crfs/{id}")
    public Map<String,Object> discard(@PathVariable UUID id){
        if(db.update("DELETE FROM medical_crf WHERE id=? AND status='REVIEW'",id)!=1)throw conflict("Only unapproved snapshot can be discarded");
        return Map.of("discarded",true);
    }
}
