package com.formagent.api;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowControllerTest {
    final ObjectMapper mapper = new ObjectMapper();
    final WorkflowController controller = new WorkflowController(null,mapper,null,null);
    final String config = """
        {"formKey":"lab","name":"Lab","fields":[{"code":"wbc","label":"WBC","type":"decimal","required":true,"unit":"10^9/L"}]}
        """;
    final String draft = """
        {"wbc":{"status":"found","rawValue":"6.25","rawUnit":"10^9/L","evidenceBlockIds":["b1"],"issues":[]}}
        """;
    @Test void rejectsDuplicate() throws Exception {
        var body = mapper.readTree(config);
        var arr = (com.fasterxml.jackson.databind.node.ArrayNode)body.path("fields");
        arr.add(arr.get(0));
        assertThrows(ResponseStatusException.class,()->controller.normalizeForm(body));
    }
    @Test void requiresConfirmation() throws Exception {
        var schema=controller.normalizeForm(mapper.readTree(config));
        var original=mapper.readTree(draft);
        assertThrows(ResponseStatusException.class,()->controller.normalizeReview(schema,original,mapper.readTree("{}")));
    }
    @Test void rejectsUnexplainedCorrection() throws Exception {
        var schema=controller.normalizeForm(mapper.readTree(config));
        var original=mapper.readTree(draft);
        var body=mapper.readTree("{\"confirmed\":true,\"values\":{\"wbc\":\"6.5\"},\"notes\":{}}");
        assertThrows(ResponseStatusException.class,()->controller.normalizeReview(schema,original,body));
    }
    @Test void storesTypedValueAndOriginal() throws Exception {
        var schema=controller.normalizeForm(mapper.readTree(config));
        var original=mapper.readTree(draft);
        var body=mapper.readTree("{\"confirmed\":true,\"values\":{\"wbc\":\"6.5\"},\"notes\":{\"wbc\":\"checked original\"}}");
        var reviewed=controller.normalizeReview(schema,original,body);
        assertEquals("6.5",reviewed.path("values").path("wbc").asText());
        assertEquals("6.25",reviewed.path("audit").path("wbc").path("original").path("rawValue").asText());
    }
    @Test void requiredFieldCannotBeMissing() throws Exception {
        var schema=controller.normalizeForm(mapper.readTree(config));
        var body=mapper.readTree("{\"confirmed\":true,\"values\":{\"wbc\":null},\"notes\":{\"wbc\":\"not found\"}}");
        assertThrows(ResponseStatusException.class,()->controller.normalizeReview(schema,mapper.readTree(draft),body));
    }
}
