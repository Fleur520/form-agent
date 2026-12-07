package com.formagent.api;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/drafts")
public class DraftController {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final WorkflowController workflow;
    public DraftController(JdbcTemplate db,ObjectMapper mapper,WorkflowController workflow){this.db=db;this.mapper=mapper;this.workflow=workflow;}
    private JsonNode parse(String raw){try{return mapper.readTree(raw);}catch(Exception e){throw new IllegalStateException("Invalid stored draft",e);}}
    @PostMapping
    public Map<String,Object> create(@RequestBody JsonNode body){
        UUID id=UUID.randomUUID();
        var schema=workflow.normalizeForm(body.path("schema"));
        db.update("INSERT INTO form_draft(id,schema_json) VALUES(?,CAST(? AS jsonb))",id,schema.toString());
        return get(id);
    }
    @PutMapping("/{id}")
    public Map<String,Object> update(@PathVariable UUID id,@RequestBody JsonNode body){
        var schema=workflow.normalizeForm(body.path("schema"));
        long revision=body.path("revision").asLong(-1);
        if(db.update("UPDATE form_draft SET schema_json=CAST(? AS jsonb),revision=revision+1,updated_at=now() WHERE id=? AND revision=?",
            schema.toString(),id,revision)!=1)throw new ResponseStatusException(HttpStatus.CONFLICT,"Draft changed or does not exist");
        return get(id);
    }
    @GetMapping("/{id}")
    public Map<String,Object> get(@PathVariable UUID id){
        var rows=db.query("SELECT id,revision,schema_json::text,updated_at FROM form_draft WHERE id=?",this::row,id);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Draft not found");
        return rows.getFirst();
    }
    @GetMapping
    public List<Map<String,Object>> list(){
        return db.query("SELECT id,revision,schema_json::text,updated_at FROM form_draft ORDER BY updated_at DESC LIMIT 100",this::row);
    }
    private Map<String,Object> row(java.sql.ResultSet r,int i)throws java.sql.SQLException{
        return Map.of("id",r.getObject(1),"revision",r.getLong(2),"schema",parse(r.getString(3)),"updatedAt",r.getTimestamp(4).toInstant().toString());
    }
}
