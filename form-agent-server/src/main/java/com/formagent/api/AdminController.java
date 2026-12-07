package com.formagent.api;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin")
public class AdminController {
    private final JdbcTemplate db;
    public AdminController(JdbcTemplate db){this.db=db;}
    @GetMapping("/metrics")
    public Map<String,Object> metrics(){
        return Map.of("tasks",db.queryForList("SELECT status,count(*) AS count FROM extraction_task GROUP BY status"),
          "reviewed",db.queryForObject("SELECT count(*) FROM extraction_task WHERE status='COMPLETED'",Long.class),
          "documents",db.queryForObject("SELECT count(*) FROM document_blob",Long.class),
          "recentAverageWorkerMs",db.queryForObject("SELECT COALESCE(avg((result_json->>'workerDurationMs')::numeric),0) FROM extraction_task WHERE updated_at>now()-interval '24 hours' AND result_json ? 'workerDurationMs'".replace("result_json ? 'workerDurationMs'","result_json->>'workerDurationMs' IS NOT NULL"),java.math.BigDecimal.class));
    }
    @GetMapping("/audit")
    public List<Map<String,Object>> audit(){
        return db.queryForList("SELECT actor,method,route,status,created_at FROM access_audit ORDER BY id DESC LIMIT 100");
    }
}
