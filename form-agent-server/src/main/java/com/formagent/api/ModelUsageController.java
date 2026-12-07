package com.formagent.api;
import java.util.*;
import java.math.BigDecimal;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/model-usage")
public class ModelUsageController {
    private final JdbcTemplate db;private final boolean auth;
    public ModelUsageController(JdbcTemplate db,Environment env){this.db=db;auth=env.getProperty("formagent.auth.enabled",Boolean.class,false);}
    private void guard(){if(!auth)throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Enable authentication");}
    @GetMapping
    public List<Map<String,Object>> usage(@RequestParam(defaultValue="7") int days){
        guard();
        if(days<1||days>30)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Days 1-30");
        return db.queryForList("""
            SELECT e.endpoint,e.model,count(*) AS calls,count(*) FILTER(WHERE NOT e.success) AS failures,
             round(avg(e.duration_ms),1) AS avg_ms,percentile_cont(0.95) WITHIN GROUP(ORDER BY e.duration_ms) AS p95_ms,
             sum(e.input_tokens) AS input_tokens,sum(e.output_tokens) AS output_tokens,sum(e.total_tokens) AS total_tokens,
             count(*) FILTER(WHERE e.total_tokens IS NULL) AS unknown_usage,
             count(*) FILTER(WHERE e.input_tokens IS NOT NULL AND e.output_tokens IS NOT NULL AND r.model IS NOT NULL) AS priced_calls,
             sum((e.input_tokens*r.input_cny_per_million+e.output_tokens*r.output_cny_per_million)/1000000)
                FILTER(WHERE e.input_tokens IS NOT NULL AND e.output_tokens IS NOT NULL AND r.model IS NOT NULL) AS estimated_cny
            FROM model_usage_event e LEFT JOIN model_usage_rate r ON r.endpoint=e.endpoint AND r.model=e.model
            WHERE e.created_at>=now()-?*interval '1 day' GROUP BY e.endpoint,e.model ORDER BY e.model,e.endpoint
            """,days);
    }
    private BigDecimal rate(JsonNode b,String k){
        try{
            String raw=b.path(k).asText();
            if(!raw.matches("\\d{1,6}(?:\\.\\d{1,6})?"))throw new IllegalArgumentException();
            return new BigDecimal(raw);
        }catch(RuntimeException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid nonnegative decimal rate");}
    }
    @GetMapping("/rates")
    public List<Map<String,Object>> rates(){
        guard();return db.queryForList("SELECT * FROM model_usage_rate ORDER BY model,endpoint LIMIT 200");
    }
    @PostMapping("/rates")
    public Map<String,Object> setRate(@RequestBody JsonNode b){
        guard();String endpoint=b.path("endpoint").asText(),model=b.path("model").asText();
        if(!Set.of("chat/completions","layout_parsing").contains(endpoint)||!model.matches("[A-Za-z0-9_.:-]{1,128}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid endpoint/model");
        BigDecimal in=rate(b,"inputCnyPerMillion"),out=rate(b,"outputCnyPerMillion");
        db.update("""
           INSERT INTO model_usage_rate(endpoint,model,input_cny_per_million,output_cny_per_million)
           VALUES(?,?,?,?) ON CONFLICT(endpoint,model) DO UPDATE SET input_cny_per_million=excluded.input_cny_per_million,
             output_cny_per_million=excluded.output_cny_per_million,updated_at=now()
           """,endpoint,model,in,out);
        return Map.of("saved",true);
    }
}
