package com.formagent.api;
import java.util.*;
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
    @GetMapping
    public List<Map<String,Object>> usage(@RequestParam(defaultValue="7") int days){
        if(!auth)throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Enable authentication");
        if(days<1||days>30)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Days 1-30");
        return db.queryForList("""
            SELECT endpoint,model,count(*) AS calls,count(*) FILTER(WHERE NOT success) AS failures,
             round(avg(duration_ms),1) AS avg_ms,percentile_cont(0.95) WITHIN GROUP(ORDER BY duration_ms) AS p95_ms,
             sum(input_tokens) AS input_tokens,sum(output_tokens) AS output_tokens,sum(total_tokens) AS total_tokens,
             count(*) FILTER(WHERE total_tokens IS NULL) AS unknown_usage
            FROM model_usage_event WHERE created_at>=now()-?*interval '1 day' GROUP BY endpoint,model ORDER BY model,endpoint
            """,days);
    }
}
