package com.formagent.api;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import java.io.IOException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/tasks")
public class TaskOperationsController {
    private final JdbcTemplate db;
    private final WorkflowController workflow;
    private final ExecutorService events=new ThreadPoolExecutor(0,16,30,TimeUnit.SECONDS,new SynchronousQueue<>());
    public TaskOperationsController(JdbcTemplate db,WorkflowController workflow){this.db=db;this.workflow=workflow;}
    private Map<String,Object> status(UUID id){
        var rows=db.query("SELECT status,attempts,fence,updated_at FROM extraction_task WHERE id=?",
            (r,i)->Map.<String,Object>of("id",id,"status",r.getString(1),"attempts",r.getInt(2),"fence",r.getLong(3),"updatedAt",r.getTimestamp(4).toInstant().toString()),id);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Task not found");
        return rows.getFirst();
    }
    @GetMapping("/{id}/status")
    public Map<String,Object> taskStatus(@PathVariable UUID id){return status(id);}
    @GetMapping(value="/{id}/events",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable UUID id){
        status(id);
        SseEmitter emitter=new SseEmitter(35_000L);
        try{
            events.execute(()->{
                try{
                    Map<String,Object> previous=Map.of();
                    for(int i=0;i<15;i++){
                        Map<String,Object> current=status(id);
                        if(!current.equals(previous)){
                            emitter.send(SseEmitter.event().name("status").data(current));
                            previous=current;
                        }else emitter.send(SseEmitter.event().comment("heartbeat"));
                        if(!Set.of("PENDING","RUNNING").contains(current.get("status")))break;
                        Thread.sleep(2000);
                    }
                    emitter.complete();
                }catch(InterruptedException ex){Thread.currentThread().interrupt();emitter.complete();}
                catch(IOException|IllegalStateException ex){emitter.complete();}
                catch(Exception ex){emitter.completeWithError(ex);}
            });
        }catch(RejectedExecutionException ex){throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Too many event streams");}
        return emitter;
    }
    @PostMapping("/{id}/retry")
    public Map<String,Object> retry(@PathVariable UUID id,@RequestBody JsonNode body){
        if(!body.path("confirmed").asBoolean(false))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Confirm possible repeat model charges");
        if(db.update("UPDATE extraction_task SET status='PENDING',result_json=NULL,lease_until=NULL,updated_at=now() WHERE id=? AND status='FAILED' AND attempts<3",id)!=1)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Only failed tasks with fewer than 3 attempts may retry");
        return workflow.task(id);
    }
    @PostMapping("/{id}/cancel")
    public Map<String,Object> cancel(@PathVariable UUID id){
        // Do not pretend to cancel an in-flight cloud request.
        if(db.update("UPDATE extraction_task SET status='FAILED',result_json=CAST(? AS jsonb),updated_at=now() WHERE id=? AND status='PENDING'",
            "{\"error\":\"Canceled before execution\"}",id)!=1)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Only pending tasks can be canceled");
        return workflow.task(id);
    }
    @PreDestroy public void close(){events.shutdownNow();}
}
