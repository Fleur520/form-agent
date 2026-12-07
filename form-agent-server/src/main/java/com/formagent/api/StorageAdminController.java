package com.formagent.api;
import java.util.Map;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
@RestController
@RequestMapping("/api/admin/storage")
public class StorageAdminController {
    private final DocumentStorage storage;private final boolean auth;
    public StorageAdminController(DocumentStorage storage,Environment env){this.storage=storage;auth=env.getProperty("formagent.auth.enabled",Boolean.class,false);}
    private void guard(){if(!auth)throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Enable admin authentication");}
    @GetMapping public Map<String,Object> stats(){guard();return storage.stats();}
    @PostMapping("/migrate") public Map<String,Object> migrate(@RequestBody JsonNode body){guard();return storage.migrate(body.path("limit").asInt(10),body.path("confirmed").asBoolean(false));}
}
