package com.formagent.api;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import java.security.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.context.request.*;

@Component
public class MedicalAccess {
    private final JdbcTemplate db;
    static final int ITERATIONS=600_000;
    public MedicalAccess(JdbcTemplate db){this.db=db;}
    public record Principal(String username,String role){}
    static String hash(String password){
        byte[] salt=new byte[16];new SecureRandom().nextBytes(salt);
        return Base64.getEncoder().encodeToString(salt)+":"+Base64.getEncoder().encodeToString(derive(password,salt));
    }
    private static byte[] derive(String password,byte[] salt){
        PBEKeySpec spec=new PBEKeySpec(password.toCharArray(),salt,ITERATIONS,256);
        try{return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();}
        catch(GeneralSecurityException e){throw new IllegalStateException(e);}
        finally{spec.clearPassword();}
    }
    Principal authenticate(String user,String password){
        if(!user.matches("[A-Za-z0-9_-]{1,64}")||password.length()>256)return null;
        var rows=db.queryForList("SELECT role,password_hash,enabled FROM medical_account WHERE username=?",user);
        if(rows.isEmpty())return null;
        var row=rows.getFirst();
        if(!Boolean.TRUE.equals(row.get("enabled")))return null;
        try{
            String[] parts=row.get("password_hash").toString().split(":");
            if(MessageDigest.isEqual(Base64.getDecoder().decode(parts[1]),derive(password,Base64.getDecoder().decode(parts[0]))))
                return new Principal(user,row.get("role").toString());
        }catch(IllegalArgumentException ex){return null;}
        return null;
    }
    static String actor(){
        var attrs=RequestContextHolder.getRequestAttributes();
        if(attrs instanceof ServletRequestAttributes a){
            Object user=a.getRequest().getAttribute("formagent.medicalUser");
            if(user instanceof String s)return s;
        }
        return null; // trusted worker or legacy mock/admin; filter blocks legacy nonadmin medical traffic.
    }
    public void require(String user,String type,UUID id){
        if(user==null)return;
        String query=switch(type){
            case "projects" -> "SELECT id AS project_id FROM medical_project WHERE id=?";
            case "centers" -> "SELECT project_id FROM medical_center WHERE id=?";
            case "subjects" -> "SELECT c.project_id FROM medical_subject s JOIN medical_center c ON c.id=s.center_id WHERE s.id=?";
            case "reports" -> "SELECT c.project_id FROM medical_report r JOIN medical_subject s ON s.id=r.subject_id JOIN medical_center c ON c.id=s.center_id WHERE r.id=?";
            case "visits" -> "SELECT c.project_id FROM medical_visit v JOIN medical_subject s ON s.id=v.subject_id JOIN medical_center c ON c.id=s.center_id WHERE v.id=?";
            case "crfs" -> "SELECT c.project_id FROM medical_crf r JOIN medical_visit v ON v.id=r.visit_id JOIN medical_subject s ON s.id=v.subject_id JOIN medical_center c ON c.id=s.center_id WHERE r.id=?";
            case "batches" -> "SELECT c.project_id FROM medical_batch b JOIN medical_subject s ON s.id=b.subject_id JOIN medical_center c ON c.id=s.center_id WHERE b.id=?";
            default -> throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        };
        if(db.queryForObject("SELECT count(*) FROM ("+query+") p JOIN medical_project_member m ON m.project_id=p.project_id WHERE m.username=?",Long.class,id,user)!=1L)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Medical resource unavailable");
    }
    public void requireSubject(UUID id){require(actor(),"subjects",id);}
    public List<Map<String,Object>> projects(){
        String user=actor();
        if(user==null)return db.queryForList("SELECT id,code,name FROM medical_project ORDER BY code LIMIT 200");
        return db.queryForList("SELECT p.id,p.code,p.name FROM medical_project p JOIN medical_project_member m ON m.project_id=p.id WHERE m.username=? ORDER BY p.code LIMIT 200",user);
    }
    public void authorizePath(String user,String method,String path){
        if(user==null)return;
        if(path.equals("/api/medical/projects")&&method.equals("GET"))return;
        // Body-subject authorization enforced by the controller, before any model or storage action.
        if(Set.of("/api/medical/reports","/api/medical/batches").contains(path)&&method.equals("POST"))return;
        String[] parts=path.substring("/api/medical/".length()).split("/");
        try{
            if(parts.length>=3&&parts[0].equals("batches")&&parts[1].equals("subjects")){
                require(user,"subjects",UUID.fromString(parts[2]));return;
            }
            if(parts.length>=2){require(user,parts[0],UUID.fromString(parts[1]));return;}
        }catch(IllegalArgumentException ignored){}
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
}
