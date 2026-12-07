package com.formagent.api;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Single-workspace RBAC. Not shared-database tenant isolation. */
@Component
public class WorkspaceAccessFilter extends OncePerRequestFilter {
    private final boolean enabled;
    private final Map<String,String> credentials;
    private final JdbcTemplate db;
    public WorkspaceAccessFilter(@Value("${formagent.auth.enabled:false}") boolean enabled,
      @Value("${formagent.auth.admin:}") String admin,@Value("${formagent.auth.designer:}") String designer,
      @Value("${formagent.auth.collector:}") String collector,@Value("${formagent.auth.reviewer:}") String reviewer,
      @Value("${formagent.auth.viewer:}") String viewer,@Value("${formagent.auth.model-mode:mock}") String mode,JdbcTemplate db){
        this.enabled=enabled;this.db=db;
        credentials=Map.of("admin",admin,"designer",designer,"collector",collector,"reviewer",reviewer,"viewer",viewer);
        if(!enabled&&"live".equals(mode))throw new IllegalStateException("Live mode requires workspace authentication");
        if(enabled&&(credentials.values().stream().anyMatch(p->p.length()<16)||new HashSet<>(credentials.values()).size()!=5))
            throw new IllegalStateException("Configure five distinct role passwords, at least 16 characters each");
    }
    static boolean allowed(String role,String method,String path){
        if("admin".equals(role))return true;
        if(path.equals("/api/health"))return true;
        if(path.startsWith("/api/admin"))return false;
        if(path.startsWith("/api/medical")){
            if(method.equals("GET"))return !role.equals("designer")||path.equals("/api/medical/projects")||path.equals("/api/medical/dictionary");
            if(path.endsWith("/approve")||path.endsWith("/correct")||path.endsWith("/crop-review"))return role.equals("reviewer");
            if(path.endsWith("/page"))return Set.of("reviewer","collector","viewer").contains(role);
            return role.equals("collector");
        }
        if(path.equals("/api/extract"))return false;
        if(path.startsWith("/api/copilot")||path.startsWith("/api/drafts"))
            return role.equals("designer");
        if(path.startsWith("/api/forms"))return method.equals("GET")||role.equals("designer");
        if(path.startsWith("/api/tasks")){
            if(role.equals("designer"))return method.equals("GET")&&path.equals("/api/tasks");
            if(method.equals("GET"))return true;
            if(path.endsWith("/review")||path.contains("/vision/"))return role.equals("reviewer");
            if(path.equals("/api/tasks")||path.endsWith("/retry")||path.endsWith("/cancel"))return role.equals("collector");
        }
        return false;
    }
    @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)throws ServletException,IOException{
        String path=req.getRequestURI().substring(req.getContextPath().length());
        if(!path.startsWith("/api/")||path.equals("/api/health")){chain.doFilter(req,res);return;}
        if(!enabled){chain.doFilter(req,res);return;}
        // Browser ambient Basic credentials must not authorize cross-site mutations.
        if(!Set.of("GET","HEAD","OPTIONS").contains(req.getMethod())&&"cross-site".equals(req.getHeader("Sec-Fetch-Site"))){
            res.sendError(403);return;
        }
        String role=authenticate(req.getHeader("Authorization"));
        if(role==null){
            res.setHeader("WWW-Authenticate","Basic realm=\"FormAgent\", charset=\"UTF-8\"");
            res.sendError(401);return;
        }
        if(!allowed(role,req.getMethod(),path)){res.sendError(403);return;}
        req.setAttribute("formagent.actor",role);
        try{chain.doFilter(req,res);}finally{
            if(!Set.of("GET","HEAD","OPTIONS").contains(req.getMethod())){
                // Never log credentials, request bodies, document data or query strings.
                db.update("INSERT INTO access_audit(actor,method,route,status) VALUES(?,?,?,?)",
                    role,req.getMethod(),path.substring(0,Math.min(200,path.length())),res.getStatus());
            }
        }
    }
    private String authenticate(String header){
        if(header==null||!header.startsWith("Basic "))return null;
        try{
            String[] parts=new String(Base64.getDecoder().decode(header.substring(6)),StandardCharsets.UTF_8).split(":",2);
            if(parts.length!=2||!credentials.containsKey(parts[0]))return null;
            return MessageDigest.isEqual(parts[1].getBytes(StandardCharsets.UTF_8),credentials.get(parts[0]).getBytes(StandardCharsets.UTF_8))?parts[0]:null;
        }catch(IllegalArgumentException ex){return null;}
    }
}
