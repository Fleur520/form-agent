package com.formagent.api;

import io.minio.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DocumentStorage {
    private final JdbcTemplate db;
    private final MinioClient client;
    private final String bucket;
    private final boolean live;
    private static final int MAX=10_500_000;
    private static final Set<String> MIME=Set.of("image/png","image/jpeg","application/pdf");
    record Payload(String media,byte[] bytes){}
    public DocumentStorage(JdbcTemplate db,Environment env){
        this.db=db;
        String backend=env.getProperty("STORAGE_BACKEND","postgres");
        live="live".equals(env.getProperty("GLM_MODE","mock"));
        bucket=env.getProperty("MINIO_BUCKET","formagent-documents");
        if(!Set.of("minio","postgres").contains(backend))throw new IllegalArgumentException("Invalid storage backend");
        if("minio".equals(backend)){
            String access=env.getRequiredProperty("MINIO_ACCESS_KEY"), secret=env.getRequiredProperty("MINIO_SECRET_KEY");
            if(live&&(secret.length()<24||secret.equals("local-minio-dev-only-change-me")))throw new IllegalStateException("Set non-default MinIO credentials in live mode");
            client=MinioClient.builder().endpoint(env.getRequiredProperty("MINIO_ENDPOINT")).credentials(access,secret).build();
            client.setTimeout(5000,30000,30000);
        }else client=null;
    }
    public static String hash(String content){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception ex){throw new IllegalStateException(ex);}
    }
    static Payload decode(String content){
        if(!content.startsWith("data:"))return new Payload("text/plain",content.getBytes(StandardCharsets.UTF_8));
        int comma=content.indexOf(',');
        if(comma<0||!content.substring(0,comma).endsWith(";base64"))throw new IllegalArgumentException("Invalid data URI");
        String mime=content.substring(5,comma-7);
        if(!MIME.contains(mime))throw new IllegalArgumentException("Unsupported MIME");
        byte[] bytes=Base64.getDecoder().decode(content.substring(comma+1));
        if(bytes.length>MAX||!encode(mime,bytes).equals(content))throw new IllegalArgumentException("Noncanonical or oversized source");
        return new Payload(mime,bytes);
    }
    static String encode(String mime,byte[] bytes){
        return "text/plain".equals(mime)?new String(bytes,StandardCharsets.UTF_8):"data:"+mime+";base64,"+Base64.getEncoder().encodeToString(bytes);
    }
    private ResponseStatusException unavailable(){return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Document storage unavailable");}
    private synchronized void ensureBucket()throws Exception{
        if(!client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())){
            try{client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());}
            catch(Exception e){if(!client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build()))throw e;}
        }
    }
    private byte[] readObject(String key,long size)throws Exception{
        if(size<0||size>MAX)throw new IOException("Invalid object size");
        try(var in=client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())){
            byte[] bytes=in.readNBytes((int)size+1);
            if(bytes.length!=size)throw new IOException("Object size mismatch");
            return bytes;
        }
    }
    private void upload(String hash,Payload payload)throws Exception{
        ensureBucket();
        String key="sha256/"+hash.substring(0,2)+"/"+hash;
        try(var in=new ByteArrayInputStream(payload.bytes())){
            client.putObject(PutObjectArgs.builder().bucket(bucket).object(key).stream(in,payload.bytes().length,-1).contentType(payload.media()).build());
        }
        // Verify exact legacy representation before clearing any database copy.
        String restored=encode(payload.media(),readObject(key,payload.bytes().length));
        if(!hash(restored).equals(hash))throw new IOException("Object integrity mismatch");
    }
    public String store(String content){
        String hash=hash(content);
        if(db.queryForObject("SELECT count(*) FROM document_blob WHERE sha256=?",Long.class,hash)>0)return hash;
        if(client==null){
            db.update("INSERT INTO document_blob(sha256,content) VALUES(?,?) ON CONFLICT DO NOTHING",hash,content);
            return hash;
        }
        Payload payload;
        try{payload=decode(content);}catch(IllegalArgumentException e){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid file encoding");}
        if(payload.bytes().length>MAX)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Source too large");
        try{upload(hash,payload);}catch(Exception e){throw unavailable();}
        db.update("INSERT INTO document_blob(sha256,object_key,media_type,byte_size,migrated_at) VALUES(?,?,?,?,now()) ON CONFLICT DO NOTHING",hash,"sha256/"+hash.substring(0,2)+"/"+hash,payload.media(),payload.bytes().length);
        return hash;
    }
    public String read(String hash){
        if(hash==null||!hash.matches("[a-f0-9]{64}"))throw unavailable();
        var rows=db.queryForList("SELECT content,object_key,media_type,byte_size FROM document_blob WHERE sha256=?",hash);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Source unavailable");
        var row=rows.getFirst();
        if(row.get("object_key")==null){
            if(row.get("content")==null)throw unavailable();
            String content=row.get("content").toString();
            if(!hash(content).equals(hash))throw unavailable();
            return content;
        }
        if(client==null)throw unavailable();
        try{
            String result=encode(row.get("media_type").toString(),readObject(row.get("object_key").toString(),((Number)row.get("byte_size")).longValue()));
            if(!hash(result).equals(hash))throw new IOException("Source integrity mismatch");
            return result;
        }catch(Exception e){throw unavailable();}
    }
    public Map<String,Object> migrate(int limit,boolean confirmed){
        if(client==null)throw new ResponseStatusException(HttpStatus.CONFLICT,"MinIO not enabled");
        if(!confirmed||limit<1||limit>50)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Confirm migration; batch 1-50");
        var hashes=db.queryForList("SELECT sha256 FROM document_blob WHERE object_key IS NULL ORDER BY created_at,sha256 LIMIT ?",String.class,limit);
        int moved=0,skipped=0;
        for(String hash:hashes){
            String content=read(hash);
            Payload payload;
            try{payload=decode(content);if(payload.bytes().length>MAX)throw new IllegalArgumentException();}
            catch(IllegalArgumentException e){skipped++;continue;}
            try{upload(hash,payload);}catch(Exception e){throw unavailable();}
            moved+=db.update("UPDATE document_blob SET object_key=?,media_type=?,byte_size=?,migrated_at=now(),content=NULL WHERE sha256=? AND object_key IS NULL AND content=?", "sha256/"+hash.substring(0,2)+"/"+hash,payload.media(),payload.bytes().length,hash,content);
        }
        return Map.of("migrated",moved,"skipped",skipped,"remaining",db.queryForObject("SELECT count(*) FROM document_blob WHERE object_key IS NULL",Long.class));
    }
    public Map<String,Object> stats(){
        return Map.of("backend",client==null?"postgres":"minio","legacy",db.queryForObject("SELECT count(*) FROM document_blob WHERE object_key IS NULL",Long.class),"objects",db.queryForObject("SELECT count(*) FROM document_blob WHERE object_key IS NOT NULL",Long.class));
    }
}
