package com.formagent.api;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.io.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/medical")
public class MedicalExportController {
    private final JdbcTemplate db;private final ObjectMapper mapper;
    public MedicalExportController(JdbcTemplate db,ObjectMapper mapper){this.db=db;this.mapper=mapper;}
    private JsonNode parse(Object raw)throws IOException{return mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(raw.toString());}
    @GetMapping("/projects/{id}/export.xlsx")
    public ResponseEntity<byte[]> export(@PathVariable UUID id)throws IOException{
        if(db.queryForObject("SELECT count(*) FROM medical_project WHERE id=?",Long.class,id)!=1L)throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var reports=db.queryForList("""
            SELECT c.code AS center,s.code AS subject,r.id,r.report_code,r.observed_at,r.analysis_json
            FROM medical_report r JOIN medical_subject s ON s.id=r.subject_id JOIN medical_center c ON c.id=s.center_id
            WHERE c.project_id=? AND r.status='APPROVED' ORDER BY c.code,s.code,r.observed_at,r.id LIMIT 1001
            """,id);
        var crfs=db.queryForList("""
            SELECT c.code AS center,s.code AS subject,v.code AS visit,f.form_key,f.version,r.id,r.snapshot
            FROM medical_crf r JOIN medical_visit v ON v.id=r.visit_id JOIN medical_subject s ON s.id=v.subject_id
            JOIN medical_center c ON c.id=s.center_id JOIN form_version f ON f.id=r.form_version_id
            WHERE c.project_id=? AND r.status='APPROVED' ORDER BY f.form_key,f.version,c.code,s.code,v.code LIMIT 1001
            """,id);
        if(reports.size()>1000||crfs.size()>1000)throw new ResponseStatusException(HttpStatus.CONFLICT,"Export limit exceeded; split project export");
        try(XSSFWorkbook wb=new XSSFWorkbook();ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
            Sheet longSheet=wb.createSheet("检验长表");
            row(longSheet,0,"中心","受试者","报告ID","报告编号","观察时间","概念编码","原始结果","原始单位","比较符","标准值","标准单位","原始行ID","证据ID","参考范围","原始标记","规则版本","结果类型","缺失原因");
            int i=1;
            for(var report:reports)for(JsonNode obs:parse(report.get("analysis_json")).path("observations")){
                if(i>30000)throw new ResponseStatusException(HttpStatus.CONFLICT,"Observation export limit exceeded");
                JsonNode n=obs.path("normalized");
                row(longSheet,i++,report.get("center"),report.get("subject"),report.get("id"),report.get("report_code"),report.get("observed_at"),obs.path("conceptCode").asText(""),obs.path("rawValue").asText(""),obs.path("rawUnit").asText(""),n.path("comparator").asText(""),n.path("value").asText(""),n.path("unit").asText(""),obs.path("rowId").asText(""),obs.path("evidenceBlockIds").toString(),obs.path("reference").asText(""),obs.path("flag").asText(""),obs.path("ruleVersion").asText(""),n.path("kind").asText(""),n.path("reason").asText(""));
            }
            Sheet lineage=wb.createSheet("CRF溯源");
            row(lineage,0,"CRF ID","字段","状态","报告ID","原始行ID","证据ID","原始结果","原始单位");
            Sheet dictionary=wb.createSheet("数据字典");
            row(dictionary,0,"表单","版本","字段编码","名称","类型","单位","医学概念","映射方式","必填");
            Map<String,Sheet> sheets=new LinkedHashMap<>();Map<String,Integer> indices=new HashMap<>();int l=1,d=1;
            for(var crf:crfs){
                JsonNode snapshot=parse(crf.get("snapshot")),fields=snapshot.path("fields");
                String key=crf.get("form_key")+":"+crf.get("version");
                Sheet sheet=sheets.get(key);
                if(sheet==null){
                    sheet=wb.createSheet("CRF_"+(sheets.size()+1));sheets.put(key,sheet);indices.put(key,1);
                    List<Object> headers=new ArrayList<>(List.of("中心","受试者","访视","表单","版本","CRF ID"));
                    for(JsonNode field:snapshot.path("schema").path("fields")){
                        headers.add(field.path("code").asText());
                        row(dictionary,d++,crf.get("form_key"),crf.get("version"),field.path("code").asText(),field.path("label").asText(),field.path("type").asText(),field.path("unit").asText(""),field.path("medicalConcept").asText(),field.path("medicalValue").asText(),field.path("required").asBoolean());
                    }
                    row(sheet,0,headers.toArray());
                }
                List<Object> values=new ArrayList<>(List.of(crf.get("center"),crf.get("subject"),crf.get("visit"),crf.get("form_key"),crf.get("version"),crf.get("id")));
                for(JsonNode field:snapshot.path("schema").path("fields")){
                    String code=field.path("code").asText();JsonNode item=fields.path(code),source=item.path("source"),obs=source.path("observation");
                    values.add(item.path("value").asText(""));
                    row(lineage,l++,crf.get("id"),code,item.path("status").asText(),source.path("reportId").asText(""),obs.path("rowId").asText(""),obs.path("evidenceBlockIds").isMissingNode()?"":obs.path("evidenceBlockIds").toString(),obs.path("rawValue").asText(""),obs.path("rawUnit").asText(""));
                }
                row(sheet,indices.get(key),values.toArray());indices.compute(key,(k,v)->v+1);
            }
            wb.write(bytes);
            return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\"medical-"+id+".xlsx\"").body(bytes.toByteArray());
        }
    }
    private void row(Sheet s,int n,Object... values){
        Row r=s.createRow(n);
        for(int j=0;j<values.length;j++){
            String value=Objects.toString(values[j],"");
            if(value.length()>32767)throw new ResponseStatusException(HttpStatus.CONFLICT,"Cell exceeds Excel length limit");
            r.createCell(j,CellType.STRING).setCellValue(value);
        }
    }
}
