package com.formagent.api;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/copilot")
public class CopilotController {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final WorkflowController workflow;
    private final ExtractionController ai;
    public CopilotController(JdbcTemplate db,ObjectMapper mapper,WorkflowController workflow,ExtractionController ai){
        this.db=db;this.mapper=mapper;this.workflow=workflow;this.ai=ai;
    }
    private ResponseStatusException error(HttpStatus status,String message){return new ResponseStatusException(status,message);}
    private JsonNode parse(String text){try{return mapper.readTree(text);}catch(Exception ex){throw error(HttpStatus.BAD_GATEWAY,"Invalid JSON");}}
    @PostMapping("/sessions")
    public Map<String,Object> session(){
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO form_copilot_session(id) VALUES(?)",id);
        return Map.of("id",id,"revision",0);
    }
    @GetMapping("/sessions/{id}")
    public Map<String,Object> history(@PathVariable UUID id){
        var rows=db.query("SELECT revision,history_json::text FROM form_copilot_session WHERE id=?",
            (r,i)->Map.<String,Object>of("id",id,"revision",r.getLong(1),"history",parse(r.getString(2))),id);
        if(rows.isEmpty())throw error(HttpStatus.NOT_FOUND,"Session not found");
        return rows.getFirst();
    }
    @PostMapping("/sessions/{id}/chat")
    public Map<String,Object> chat(@PathVariable UUID id,@RequestBody JsonNode body){
        String message=body.path("message").asText("");
        if(message.isBlank()||message.length()>4000)throw error(HttpStatus.BAD_REQUEST,"Invalid message");
        ObjectNode current=workflow.normalizeForm(body.path("schema"));
        var session=history(id);
        long revision=(Long)session.get("revision");
        ArrayNode history=(ArrayNode)session.get("history");
        ArrayNode tail=mapper.createArrayNode();
        for(int i=Math.max(0,history.size()-8);i<history.size();i++)tail.add(history.get(i));
        ObjectNode request=mapper.createObjectNode();
        request.set("schema",current);request.set("history",tail);request.put("message",message);
        var response=ai.internal("/v1/copilot",request.toString());
        if(!response.getStatusCode().is2xxSuccessful())throw error(HttpStatus.BAD_GATEWAY,"Copilot request failed");
        JsonNode answer=parse(response.getBody());
        String reply=answer.path("reply").asText("");
        if(reply.isBlank()||reply.length()>8000)throw error(HttpStatus.BAD_GATEWAY,"Invalid Copilot reply");
        UUID proposal=null;
        ObjectNode proposed=null;
        if(answer.path("schema").isObject()){
            proposed=workflow.normalizeForm(answer.path("schema"));
            // Copilot cannot silently rename the business identity or publish.
            if(!proposed.path("formKey").equals(current.path("formKey")))throw error(HttpStatus.BAD_REQUEST,"Copilot cannot rename form key");
            proposal=UUID.randomUUID();
        }
        // Optimistic revision protects concurrent chat. A model call can still be billed if race lost.
        history.addObject().put("role","user").put("content",message);
        history.addObject().put("role","assistant").put("content",reply);
        while(history.size()>40)history.remove(0);
        int updated=db.update("UPDATE form_copilot_session SET history_json=CAST(? AS jsonb),revision=revision+1,updated_at=now() WHERE id=? AND revision=?",
            history.toString(),id,revision);
        if(updated!=1)throw error(HttpStatus.CONFLICT,"Concurrent chat; refresh session");
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("reply",reply);result.put("revision",revision+1);result.put("mode",answer.path("mode").asText());
        if(proposal!=null){
            db.update("INSERT INTO form_copilot_proposal(id,session_id,base_json,proposed_json,status) VALUES(?,?,CAST(? AS jsonb),CAST(? AS jsonb),'PENDING')",
                proposal,id,current.toString(),proposed.toString());
            result.put("proposalId",proposal);result.put("schema",proposed);
        }
        return result;
    }
    @PostMapping("/proposals/{id}/apply")
    @Transactional
    public Map<String,Object> apply(@PathVariable UUID id,@RequestBody JsonNode body){
        var rows=db.query("SELECT base_json::text,proposed_json::text,status FROM form_copilot_proposal WHERE id=? FOR UPDATE",
            (r,i)->List.of(r.getString(1),r.getString(2),r.getString(3)),id);
        if(rows.isEmpty())throw error(HttpStatus.NOT_FOUND,"Proposal not found");
        var row=rows.getFirst();
        if(!"PENDING".equals(row.get(2)))throw error(HttpStatus.CONFLICT,"Proposal already resolved");
        if(!body.path("confirmed").asBoolean(false))throw error(HttpStatus.BAD_REQUEST,"Confirmation required");
        if(!workflow.normalizeForm(body.path("schema")).equals(parse(row.get(0))))
            throw error(HttpStatus.CONFLICT,"Draft changed; regenerate suggestion");
        db.update("UPDATE form_copilot_proposal SET status='APPLIED' WHERE id=?",id);
        return Map.of("schema",parse(row.get(1)));
    }
    @PostMapping("/proposals/{id}/reject")
    public Map<String,Object> reject(@PathVariable UUID id){
        if(db.update("UPDATE form_copilot_proposal SET status='REJECTED' WHERE id=? AND status='PENDING'",id)!=1)
            throw error(HttpStatus.CONFLICT,"Proposal unavailable");
        return Map.of("status","REJECTED");
    }
    @PostMapping("/preview")
    public ResponseEntity<String> preview(@RequestBody JsonNode body){
        ObjectNode current=workflow.normalizeForm(body.path("schema"));
        ObjectNode request=mapper.createObjectNode();
        request.set("schema",current);
        return ai.internal("/v1/prompt/preview",request.toString());
    }
}
