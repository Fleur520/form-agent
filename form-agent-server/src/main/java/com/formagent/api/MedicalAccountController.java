package com.formagent.api;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.core.env.Environment;

@RestController
@RequestMapping("/api/admin/medical")
public class MedicalAccountController {
    private final JdbcTemplate db;private final boolean enabled;
    public MedicalAccountController(JdbcTemplate db,Environment env){this.db=db;this.enabled=env.getProperty("formagent.auth.enabled",Boolean.class,false);}
    private void guard(){if(!enabled)throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Enable authentication before account provisioning");}
    @GetMapping("/accounts")
    public List<Map<String,Object>> list(){guard();return db.queryForList("SELECT username,role,enabled,created_at FROM medical_account ORDER BY username LIMIT 200");}
    @PostMapping("/accounts")
    public Map<String,Object> create(@RequestBody JsonNode b){
        guard();
        String user=b.path("username").asText(),role=b.path("role").asText(),password=b.path("password").asText();
        if(!user.matches("[A-Za-z0-9_-]{1,64}")||Set.of("admin","designer","collector","reviewer","viewer").contains(user)
          ||!Set.of("collector","reviewer","viewer").contains(role)||password.length()<16||password.length()>256)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid account configuration");
        if(db.update("INSERT INTO medical_account(username,role,password_hash) VALUES(?,?,?) ON CONFLICT DO NOTHING",user,role,MedicalAccess.hash(password))!=1)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Account exists");
        return Map.of("username",user,"role",role);
    }
    @PutMapping("/accounts/{user}/enabled")
    public Map<String,Object> enabled(@PathVariable String user,@RequestBody JsonNode b){
        guard();if(!b.path("enabled").isBoolean())throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Boolean required");
        if(db.update("UPDATE medical_account SET enabled=? WHERE username=?",b.path("enabled").asBoolean(),user)!=1)throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return Map.of("enabled",b.path("enabled").asBoolean());
    }
    @PutMapping("/projects/{id}/members/{user}")
    public Map<String,Object> grant(@PathVariable UUID id,@PathVariable String user){
        guard();
        if(db.queryForObject("SELECT count(*) FROM medical_account WHERE username=? AND enabled",Long.class,user)!=1L||db.queryForObject("SELECT count(*) FROM medical_project WHERE id=?",Long.class,id)!=1L)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        db.update("INSERT INTO medical_project_member(project_id,username) VALUES(?,?) ON CONFLICT DO NOTHING",id,user);return Map.of("granted",true);
    }
    @DeleteMapping("/projects/{id}/members/{user}")
    public Map<String,Object> revoke(@PathVariable UUID id,@PathVariable String user){
        guard();db.update("DELETE FROM medical_project_member WHERE project_id=? AND username=?",id,user);return Map.of("revoked",true);
    }
    @GetMapping("/projects/{id}/members")
    public List<Map<String,Object>> members(@PathVariable UUID id){guard();return db.queryForList("SELECT m.username,a.role,a.enabled FROM medical_project_member m JOIN medical_account a ON a.username=m.username WHERE project_id=? ORDER BY m.username",id);}
}
