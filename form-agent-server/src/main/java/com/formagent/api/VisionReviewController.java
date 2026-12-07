package com.formagent.api;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/tasks/{id}/vision")
public class VisionReviewController {
    private final WorkflowController workflow;
    private final ExtractionController ai;
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    public VisionReviewController(WorkflowController workflow,ExtractionController ai,JdbcTemplate db,ObjectMapper mapper){
        this.workflow=workflow;this.ai=ai;this.db=db;this.mapper=mapper;
    }
    @PostMapping("/{code}")
    public Map<String,Object> inspect(@PathVariable UUID id,@PathVariable String code,@RequestBody JsonNode body){
        if(!body.path("confirmed").asBoolean(false))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Confirm paid visual review");
        var task=workflow.task(id);
        if(!"REVIEW".equals(task.get("status")))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Task not in review");
        JsonNode input=(JsonNode)task.get("input");
        String image=input.path("imageDataUri").asText("");
        if(!image.startsWith("data:image/png;base64,")&&!image.startsWith("data:image/jpeg;base64,"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Visual review currently supports original PNG/JPEG only");
        JsonNode schema=(JsonNode)workflow.form((UUID)task.get("formVersionId")).get("schema");
        JsonNode field=null;
        for(JsonNode f:schema.path("fields"))if(code.equals(f.path("code").asText()))field=f;
        if(field==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Field not found");
        ObjectNode request=mapper.createObjectNode();
        request.set("field",field);request.put("image_data_uri",image);
        var response=ai.internal("/v1/vision/review",request.toString());
        if(!response.getStatusCode().is2xxSuccessful())
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Vision model request failed");
        JsonNode suggestion;
        try{suggestion=mapper.readTree(response.getBody());}
        catch(Exception ex){throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Invalid vision response");}
        if(suggestion==null||!suggestion.path("suggestion").isObject())
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Invalid vision response");
        UUID reviewId=UUID.randomUUID();
        db.update("INSERT INTO vision_review(id,task_id,field_code,suggestion_json) VALUES(?,?,?,CAST(? AS jsonb))",
            reviewId,id,code,suggestion.toString());
        return Map.of("id",reviewId,"fieldCode",code,"result",suggestion);
    }
    @GetMapping
    public List<Map<String,Object>> history(@PathVariable UUID id){
        workflow.task(id);
        return db.query("SELECT id,field_code,suggestion_json::text,created_at FROM vision_review WHERE task_id=? ORDER BY created_at DESC LIMIT 100",
            (r,i)->{
                JsonNode result;
                try{result=mapper.readTree(r.getString(3));}catch(Exception ex){throw new IllegalStateException("Invalid stored vision response",ex);}
                return Map.<String,Object>of("id",r.getObject(1),"fieldCode",r.getString(2),"result",result,"createdAt",r.getTimestamp(4).toInstant().toString());
            },id);
    }
}
