package com.formagent.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
public class WorkflowController {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final ExtractionController ai;

    public WorkflowController(JdbcTemplate db, ObjectMapper mapper, ExtractionController ai) {
        this.db = db;
        this.mapper = mapper;
        this.ai = ai;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Record not found");
    }
    private JsonNode parse(Object value) {
        try { return mapper.readTree(String.valueOf(value)); }
        catch (Exception ex) { throw new IllegalStateException("Invalid stored JSON", ex); }
    }
    private String requiredText(JsonNode object, String key, int max) {
        JsonNode node = object.path(key);
        if (!node.isTextual() || node.asText().isBlank() || node.asText().length() > max)
            throw bad("Invalid " + key);
        return node.asText().trim();
    }

    // Whitelist and normalize the immutable published contract.
    ObjectNode normalizeForm(JsonNode body) {
        String key = requiredText(body, "formKey", 100);
        if (!key.matches("[a-zA-Z][a-zA-Z0-9_-]{0,99}")) throw bad("Invalid formKey");
        ObjectNode schema = mapper.createObjectNode();
        schema.put("formKey", key);
        schema.put("name", requiredText(body, "name", 200));
        schema.put("domain", optionalText(body, "domain", 50));
        schema.put("extractionRules", optionalText(body, "extractionRules", 4000));
        JsonNode fields = body.path("fields");
        if (!fields.isArray() || fields.isEmpty() || fields.size() > 100) throw bad("1-100 fields required");
        ArrayNode normalized = schema.putArray("fields");
        Set<String> codes = new HashSet<>();
        for (JsonNode field : fields) {
            String code = requiredText(field, "code", 64);
            if (!code.matches("[A-Za-z][A-Za-z0-9_]{0,63}") || !codes.add(code))
                throw bad("Invalid or duplicate field code: " + code);
            String type = requiredText(field, "type", 20);
            if (!Set.of("string", "integer", "decimal", "date", "enum", "table").contains(type))
                throw bad("Unsupported field type: " + type);
            ObjectNode n = normalized.addObject();
            n.put("code", code);
            n.put("label", requiredText(field, "label", 200));
            n.put("type", type);
            n.put("required", field.path("required").asBoolean(false));
            n.put("description", optionalText(field, "description", 1000));
            String unit = optionalText(field, "unit", 100);
            if (unit.isBlank()) n.putNull("unit"); else n.put("unit", unit);
            copyStrings(field, n, "aliases", 30);
            copyStrings(field, n, "options", 100);
            copyStrings(field, n, "excludeKeywords", 30);
            n.put("section", optionalText(field, "section", 200));
            n.put("selectionStrategy", optionalText(field, "selectionStrategy", 100));
            n.put("group", optionalText(field, "group", 100));
            n.put("medicalConcept", optionalText(field,"medicalConcept",100));
            String mv=optionalText(field,"medicalValue",30);
            if(!Set.of("","quantity","comparator","unit","raw","qualitative").contains(mv))throw bad("Invalid medicalValue");
            n.put("medicalValue",mv);
            if (type.equals("enum") && n.path("options").isEmpty()) throw bad("Enum options required");
            if (type.equals("table")) {
                JsonNode children=field.path("children");
                if (!children.isArray() || children.isEmpty() || children.size()>12) throw bad("Table requires 1-12 columns");
                for(JsonNode child:children) if("table".equals(child.path("type").asText())) throw bad("Nested tables not supported");
                ObjectNode nested=mapper.createObjectNode().put("formKey","nested").put("name","nested");
                nested.set("fields",children);
                n.set("children",normalizeForm(nested).path("fields"));
            } else n.putArray("children");
        }
        return schema;
    }
    private String optionalText(JsonNode o, String key, int max) {
        JsonNode v = o.path(key);
        if (v.isMissingNode() || v.isNull()) return "";
        if (!v.isTextual() || v.asText().length() > max) throw bad("Invalid " + key);
        return v.asText().trim();
    }
    private void copyStrings(JsonNode from, ObjectNode to, String key, int max) {
        ArrayNode dest = to.putArray(key);
        JsonNode a = from.path(key);
        if (a.isMissingNode()) return;
        if (!a.isArray() || a.size() > max) throw bad("Invalid " + key);
        Set<String> seen = new HashSet<>();
        for (JsonNode v : a) {
            if (!v.isTextual() || v.asText().isBlank() || v.asText().length() > 200)
                throw bad("Invalid " + key);
            if (seen.add(v.asText().trim())) dest.add(v.asText().trim());
        }
    }

    @PostMapping("/forms/publish")
    @Transactional
    public Map<String,Object> publish(@RequestBody JsonNode body) {
        ObjectNode schema = normalizeForm(body);
        String key = schema.path("formKey").asText();
        // PostgreSQL transaction-scoped advisory lock serializes revisions of the same key.
        db.query("SELECT pg_advisory_xact_lock(hashtext(?))", (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> { rs.next(); return null; }, key);
        Integer next = db.queryForObject("SELECT COALESCE(MAX(version),0)+1 FROM form_version WHERE form_key=?", Integer.class, key);
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO form_version(id,form_key,version,schema_json) VALUES (?,?,?,CAST(? AS jsonb))",
            id, key, next, schema.toString());
        return form(id);
    }

    @GetMapping("/forms")
    public List<Map<String,Object>> forms() {
        return db.query("SELECT id,form_key,version,schema_json,created_at FROM form_version ORDER BY created_at DESC,id DESC LIMIT 200",
            (rs,i)-> Map.of("id",rs.getObject("id"),"formKey",rs.getString("form_key"),"version",rs.getInt("version"),
                "schema",parse(rs.getObject("schema_json")),"createdAt",rs.getTimestamp("created_at").toInstant().toString()));
    }
    @GetMapping("/forms/{id}")
    public Map<String,Object> form(@PathVariable UUID id) {
        var rows = db.query("SELECT id,form_key,version,schema_json,created_at FROM form_version WHERE id=?",
            (rs,i)-> Map.<String,Object>of("id",rs.getObject("id"),"formKey",rs.getString("form_key"),"version",rs.getInt("version"),
                "schema",parse(rs.getObject("schema_json")),"createdAt",rs.getTimestamp("created_at").toInstant().toString()), id);
        if (rows.isEmpty()) throw missing();
        return rows.getFirst();
    }

    @PostMapping("/tasks")
    public Map<String,Object> createTask(@RequestBody JsonNode body) {
        UUID id = uuid(body, "taskId");
        UUID formId = uuid(body, "formVersionId");
        form(formId);
        String text = optionalText(body, "documentText", 80000);
        String image = optionalText(body, "imageDataUri", 14_000_000);
        if (text.isBlank() == image.isBlank()) throw bad("Provide exactly one document source");
        if (!image.isBlank() && !image.startsWith("data:image/png;base64,")
            && !image.startsWith("data:image/jpeg;base64,") && !image.startsWith("data:application/pdf;base64,"))
            throw bad("PNG, JPEG or PDF required");
        ObjectNode input = mapper.createObjectNode();
        input.put("documentText", text); input.put("imageDataUri", image);
        if (!image.isBlank()) {
            String hash=storeDocument(image);
            input.put("imageDataUri","");input.put("documentHash",hash);
        }
        input.put("filename", optionalText(body, "filename", 255));
        int inserted = db.update("""
            INSERT INTO extraction_task(id,form_version_id,idempotency_key,status,input_json,attempts)
            VALUES (?,?,?,'PENDING',CAST(? AS jsonb),0) ON CONFLICT (id) DO NOTHING
            """, id, formId, id.toString(), input.toString());
        if (inserted == 0) {
            Map<String,Object> existing = task(id);
            if (!formId.toString().equals(existing.get("formVersionId").toString()) || !hydrateInput(input).equals(existing.get("input")))
                throw conflict("Task ID already used for a different input");
            return existing;
        }
        return task(id);
    }
    private String storeDocument(String content) {
        // Content-addressed source storage; hash includes the MIME prefix.
        String hash;
        try {
            hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
        db.update("INSERT INTO document_blob(sha256,content) VALUES(?,?) ON CONFLICT DO NOTHING",hash,content);
        return hash;
    }
    JsonNode hydrateInput(JsonNode stored) {
        if(!stored.path("documentHash").isTextual())return stored;
        ObjectNode result=(ObjectNode)stored.deepCopy();
        String content=db.queryForObject("SELECT content FROM document_blob WHERE sha256=?",String.class,stored.path("documentHash").asText());
        result.put("imageDataUri",content);
        return result;
    }
    private UUID uuid(JsonNode body, String key) {
        try { return UUID.fromString(requiredText(body, key, 36)); }
        catch (IllegalArgumentException ex) { throw bad("Invalid " + key); }
    }
    @GetMapping("/tasks")
    public List<Map<String,Object>> tasks(@RequestParam(required=false) String status) {
        if (status != null && !Set.of("PENDING","RUNNING","REVIEW","FAILED","COMPLETED").contains(status)) throw bad("Invalid status");
        String sql = """
            SELECT t.id,t.form_version_id,t.status,t.created_at,t.updated_at,f.form_key,f.version,
                   f.schema_json->>'name' AS form_name
            FROM extraction_task t JOIN form_version f ON f.id=t.form_version_id
            """;
        if (status != null) return db.query(sql+" WHERE t.status=? ORDER BY t.created_at DESC,t.id DESC LIMIT 200", this::summary, status);
        return db.query(sql+" ORDER BY t.created_at DESC,t.id DESC LIMIT 200", this::summary);
    }
    private Map<String,Object> summary(java.sql.ResultSet r,int n) throws java.sql.SQLException {
        Map<String,Object> m = new LinkedHashMap<>();
        m.put("id",r.getObject("id")); m.put("formVersionId",r.getObject("form_version_id"));
        m.put("status",r.getString("status")); m.put("formKey",r.getString("form_key"));
        m.put("formName",r.getString("form_name")); m.put("version",r.getInt("version"));
        m.put("createdAt",r.getTimestamp("created_at").toInstant().toString());
        m.put("updatedAt",r.getTimestamp("updated_at").toInstant().toString());
        return m;
    }
    @GetMapping("/tasks/{id}")
    public Map<String,Object> task(@PathVariable UUID id) {
        var rows = db.query("SELECT * FROM extraction_task WHERE id=?", (rs,i)-> {
            Map<String,Object> m = new LinkedHashMap<>();
            m.put("id",rs.getObject("id")); m.put("formVersionId",rs.getObject("form_version_id"));
            m.put("status",rs.getString("status")); m.put("input",hydrateInput(parse(rs.getObject("input_json"))));
            m.put("attempts",rs.getInt("attempts")); m.put("updatedAt",rs.getTimestamp("updated_at").toInstant().toString());
            m.put("result",parse(rs.getObject("result_json"))); m.put("review",parse(rs.getObject("review_json")));
            m.put("createdAt",rs.getTimestamp("created_at").toInstant().toString());
            return m;
        }, id);
        if (rows.isEmpty()) throw missing();
        return rows.getFirst();
    }

    @PostMapping("/tasks/{id}/review")
    @Transactional
    public Map<String,Object> review(@PathVariable UUID id,@RequestBody JsonNode body) {
        var locks = db.query("SELECT status FROM extraction_task WHERE id=? FOR UPDATE",(r,i)->r.getString(1),id);
        if (locks.isEmpty()) throw missing();
        if ("COMPLETED".equals(locks.getFirst())) {
            // Exact repeated submission is idempotent; different content is rejected.
            Map<String,Object> saved = task(id);
            JsonNode old = (JsonNode) saved.get("review");
            if (old.path("submitted").equals(body)) return saved;
            throw conflict("Completed record cannot be overwritten");
        }
        if (!"REVIEW".equals(locks.getFirst())) throw conflict("Task is not ready for review");
        Map<String,Object> current = task(id);
        JsonNode schema = (JsonNode) form((UUID)current.get("formVersionId")).get("schema");
        JsonNode draft = ((JsonNode)current.get("result")).path("draft");
        ObjectNode reviewed = normalizeReview(schema, draft, body);
        db.update("UPDATE extraction_task SET status='COMPLETED',review_json=CAST(? AS jsonb),updated_at=now() WHERE id=?",
            reviewed.toString(),id);
        return task(id);
    }
    ObjectNode normalizeReview(JsonNode schema, JsonNode draft, JsonNode body) {
        if (!body.path("confirmed").asBoolean(false)) throw bad("Explicit review confirmation required");
        JsonNode values = body.path("values"), notes = body.path("notes");
        if (!values.isObject() || !notes.isObject()) throw bad("Values and notes required");
        Set<String> allowed = new HashSet<>();
        ObjectNode result = mapper.createObjectNode();
        ObjectNode normalized = result.putObject("values");
        ObjectNode audit = result.putObject("audit");
        for (JsonNode field : schema.path("fields")) {
            String code = field.path("code").asText();
            allowed.add(code);
            if (!values.has(code)) throw bad("Missing review field: " + code);
            JsonNode v = values.path(code), original = draft.path(code);
            if ("table".equals(field.path("type").asText())) {
                if (!v.isArray() || v.size()>100 || (v.isEmpty() && field.path("required").asBoolean(false))) throw bad("Invalid table: "+code);
                String note=optionalText(notes,code,2000);
                if(note.isBlank())throw bad("Table review reason required: "+code);
                ArrayNode rows=normalized.putArray(code);
                ObjectNode childSchema=mapper.createObjectNode();childSchema.set("fields",field.path("children"));
                for(int i=0;i<v.size();i++){
                    if(!v.get(i).isObject())throw bad("Invalid table row: "+code);
                    ObjectNode rowBody=mapper.createObjectNode().put("confirmed",true);
                    rowBody.set("values",v.get(i));ObjectNode rowNotes=rowBody.putObject("notes");
                    for(JsonNode child:field.path("children"))rowNotes.put(child.path("code").asText(),note);
                    rows.add(normalizeReview(childSchema,original.path("rows").path(i),rowBody).path("values"));
                }
                ObjectNode a=audit.putObject(code);a.put("note",note);a.set("original",original);a.set("reviewedRows",rows.deepCopy());
                continue;
            }
            if (!v.isNull() && !v.isTextual()) throw bad("Review values must be strings or null");
            String raw = v.isNull() ? "" : v.asText().trim();
            if (raw.length() > 10000) throw bad("Value too long: " + code);
            if (raw.isBlank() && field.path("required").asBoolean(false)) throw bad("Required field: " + code);
            String note = optionalText(notes, code, 2000);
            String old = original.path("rawValue").isNull() ? "" : original.path("rawValue").asText("");
            boolean changed = !raw.equals(old);
            boolean issue = !"found".equals(original.path("status").asText()) || !original.path("issues").isEmpty()
                || original.path("evidenceBlockIds").isEmpty();
            if ((changed || issue) && note.isBlank()) throw bad("Review reason required: " + code);
            if (raw.isBlank()) normalized.putNull(code);
            else {
                try {
                    switch(field.path("type").asText()) {
                        case "decimal" -> {
                            BigDecimal d = new BigDecimal(raw);
                            if (d.precision()>100 || Math.abs((long)d.scale())>100) throw new NumberFormatException();
                            normalized.put(code,d);
                        }
                        case "integer" -> {
                            BigDecimal d = new BigDecimal(raw);
                            if (d.precision()>100 || Math.abs((long)d.scale())>100) throw new NumberFormatException();
                            normalized.put(code,d.toBigIntegerExact());
                        }
                        case "date" -> normalized.put(code,java.time.LocalDate.parse(raw).toString());
                        case "enum" -> {
                            boolean ok=false;
                            for (JsonNode option : field.path("options")) if (raw.equals(option.asText())) ok=true;
                            if (!ok) throw new IllegalArgumentException();
                            normalized.put(code,raw);
                        }
                        default -> normalized.put(code,raw);
                    }
                } catch (RuntimeException ex) { throw bad("Invalid value or type: " + code); }
            }
            ObjectNode a = audit.putObject(code);
            a.put("reviewedValue",raw); a.put("changed",changed); a.put("note",note);
            a.set("original",original); a.set("targetUnit",field.path("unit"));
        }
        values.fieldNames().forEachRemaining(k->{if(!allowed.contains(k)) throw bad("Unknown field: "+k);});
        notes.fieldNames().forEachRemaining(k->{if(!allowed.contains(k)) throw bad("Unknown note: "+k);});
        result.set("submitted",body);
        result.put("reviewedAt",java.time.Instant.now().toString());
        return result;
    }

    @GetMapping("/tasks/{id}/export")
    public Map<String,Object> export(@PathVariable UUID id) {
        Map<String,Object> task = task(id);
        if (!"COMPLETED".equals(task.get("status"))) throw conflict("Review must be completed first");
        JsonNode review = (JsonNode) task.get("review");
        return Map.of("taskId",id,"formVersionId",task.get("formVersionId"),
            "values",review.path("values"),"reviewedAt",review.path("reviewedAt"));
    }
}
