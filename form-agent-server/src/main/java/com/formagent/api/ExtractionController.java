package com.formagent.api;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class ExtractionController {
    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10)).build();
    private final URI endpoint;
    private final String baseUrl;

    public ExtractionController(@Value("${ai.base-url}") String baseUrl) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        endpoint = URI.create(this.baseUrl + "/v1/extract");
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }

    @PostMapping(value="/extract", consumes=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> extract(@RequestBody String body) {
        return post(endpoint, body);
    }

    public ResponseEntity<String> internal(String route, String body) {
        if (!java.util.Set.of("/v1/copilot", "/v1/prompt/preview", "/v1/vision/review", "/v1/medical/analyze", "/v1/medical/page", "/v1/medical/crop-review", "/v1/medical/normalize", "/v1/medical/split").contains(route)) throw new IllegalArgumentException("Unknown internal route");
        return post(URI.create(baseUrl + route), body);
    }

    private ResponseEntity<String> post(URI target, String body) {
        if (body.length() > 15_000_000) {
            return ResponseEntity.status(413).body("{\"detail\":\"Request too large\"}");
        }
        try {
            var request = HttpRequest.newBuilder(target)
                .timeout(Duration.ofSeconds(900))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return ResponseEntity.status(response.statusCode())
                .contentType(MediaType.APPLICATION_JSON).body(response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return ResponseEntity.status(503).body("{\"detail\":\"Request interrupted\"}");
        } catch (java.io.IOException ex) {
            return ResponseEntity.status(502).body("{\"detail\":\"AI service unavailable\"}");
        }
    }
}
