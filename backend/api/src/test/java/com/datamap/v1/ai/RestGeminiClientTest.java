package com.datamap.v1.ai;

import com.datamap.v1.exception.V1ApiException;
import com.datamap.v1.exception.V1ErrorCode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RestGeminiClientTest {

    private ObjectMapper objectMapper;
    private HttpServer server;
    private GeminiProperties properties;

    @BeforeEach
    void setUp() throws IOException {
        objectMapper = new ObjectMapper();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();

        properties = new GeminiProperties();
        properties.setEnabled(true);
        properties.setApiKey("test-key-should-never-leak");
        properties.setModel("gemini-3.8-flash");
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setApiVersion("v1beta");
        properties.setApiRevision("");
        properties.setTimeoutMs(2_000);
        properties.setMaxRetries(1);
        properties.setMaxResponseBytes(8_192);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Disabled AI and missing API key fail cleanly with AI_DISABLED")
    void testDisabledAndMissingKey() {
        properties.setEnabled(false);
        RestGeminiClient client = new RestGeminiClient(properties, objectMapper);
        assertThatThrownBy(() -> client.generateStructuredJson("sys", "{}", Map.of("type", "object")))
            .isInstanceOf(V1ApiException.class)
            .extracting(e -> ((V1ApiException) e).getCode())
            .isEqualTo(V1ErrorCode.AI_DISABLED);

        properties.setEnabled(true);
        properties.setApiKey("   ");
        RestGeminiClient missingKeyClient = new RestGeminiClient(properties, objectMapper);
        assertThatThrownBy(() -> missingKeyClient.generateStructuredJson("sys", "{}", Map.of("type", "object")))
            .isInstanceOf(V1ApiException.class)
            .extracting(e -> ((V1ApiException) e).getCode())
            .isEqualTo(V1ErrorCode.AI_DISABLED);
    }

    @Test
    @DisplayName("Uses /v1beta/interactions, x-goog-api-key, store=false, response_format, and parses steps[].model_output")
    void testInteractionsApiRequestAndResponse() throws Exception {
        AtomicReference<String> capturedMethod = new AtomicReference<>();
        AtomicReference<String> capturedPath = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();
        AtomicReference<String> capturedKeyHeader = new AtomicReference<>();
        AtomicReference<String> capturedRevision = new AtomicReference<>();

        server.createContext("/v1beta/interactions", exchange -> {
            capturedMethod.set(exchange.getRequestMethod());
            capturedPath.set(exchange.getRequestURI().getPath());
            capturedKeyHeader.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            capturedRevision.set(exchange.getRequestHeaders().getFirst("Api-Revision"));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String resp = """
                {
                  "status": "completed",
                  "steps": [
                    {
                      "type": "thought",
                      "summary": "Thinking..."
                    },
                    {
                      "type": "model_output",
                      "content": [
                        { "type": "text", "text": "{\\"message\\":\\"DataMap Gemini connection successful\\"}" }
                      ]
                    }
                  ]
                }
                """;
            byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });

        RestGeminiClient client = new RestGeminiClient(properties, objectMapper);
        String out = client.generateStructuredJson(
            "SYS_PROMPT",
            "{\"meta\":1}",
            Map.of("type", "object", "properties", Map.of("message", Map.of("type", "string")), "required", List.of("message"))
        );

        assertThat(out).isEqualTo("{\"message\":\"DataMap Gemini connection successful\"}");
        assertThat(capturedMethod.get()).isEqualTo("POST");
        assertThat(capturedPath.get()).isEqualTo("/v1beta/interactions");
        assertThat(capturedKeyHeader.get()).isEqualTo("test-key-should-never-leak");
        assertThat(capturedRevision.get()).isNull();

        JsonNode reqJson = objectMapper.readTree(capturedBody.get());
        assertThat(reqJson.get("model").asText()).isEqualTo("gemini-3.8-flash");
        assertThat(reqJson.get("store").asBoolean()).isFalse();
        assertThat(reqJson.get("system_instruction").asText()).isEqualTo("SYS_PROMPT");
        assertThat(reqJson.get("input").asText()).isEqualTo("{\"meta\":1}");
        assertThat(reqJson.get("response_format").get("type").asText()).isEqualTo("text");
        assertThat(reqJson.get("response_format").get("mime_type").asText()).isEqualTo("application/json");
        assertThat(reqJson.get("response_format").get("schema").get("type").asText()).isEqualTo("object");
    }

    @Test
    @DisplayName("Maps HTTP 400, 401, 403, 404, 429, 5xx retries, malformed JSON, oversized response, and timeouts accurately")
    void testErrorMappingAndRetries() {
        AtomicInteger callCount = new AtomicInteger();
        server.createContext("/v1beta/interactions", exchange -> {
            int n = callCount.incrementAndGet();
            switch (n) {
                case 1 -> writeError(exchange, 400, "{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\",\"message\":\"Bad schema field\"}}");
                case 2 -> writeError(exchange, 401, "{\"error\":{\"code\":401,\"status\":\"UNAUTHENTICATED\",\"message\":\"Invalid API key AIzaSySecretKey1234567890\"}}");
                case 3 -> writeError(exchange, 403, "{\"error\":{\"code\":403,\"status\":\"PERMISSION_DENIED\",\"message\":\"Permission denied\"}}");
                case 4 -> writeError(exchange, 404, "{\"error\":{\"code\":404,\"status\":\"NOT_FOUND\",\"message\":\"Model not found\"}}");
                case 5 -> writeError(exchange, 429, "{\"error\":{\"code\":429,\"status\":\"RESOURCE_EXHAUSTED\",\"message\":\"Quota exceeded\"}}");
                case 6, 7 -> writeError(exchange, 503, "{\"error\":{\"code\":503,\"status\":\"UNAVAILABLE\",\"message\":\"High demand\"}}");
                case 8 -> writeOk(exchange, "{\"status\":\"completed\",\"steps\":[]}");
                case 9 -> writeOk(exchange, "{\"data\":\"" + "x".repeat(10_000) + "\"}");
                default -> {
                    try {
                        Thread.sleep(2_500);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    writeOk(exchange, "{}");
                }
            }
        });

        RestGeminiClient client = new RestGeminiClient(properties, objectMapper);

        // 1 -> 400 Invalid request
        assertThatThrownBy(() -> client.generateStructuredJson("s", "{}", Map.of()))
            .isInstanceOf(V1ApiException.class)
            .satisfies(e -> {
                V1ApiException ex = (V1ApiException) e;
                assertThat(ex.getCode()).isEqualTo(V1ErrorCode.AI_PROVIDER_INVALID_REQUEST);
                assertThat(ex.getDetails()).containsEntry("provider_status", 400);
                assertThat(ex.getDetails()).containsEntry("provider_error_status", "INVALID_ARGUMENT");
            });

        // 2 -> 401 Auth failed (API key pattern redacted from error message)
        assertThatThrownBy(() -> client.generateStructuredJson("s", "{}", Map.of()))
            .isInstanceOf(V1ApiException.class)
            .satisfies(e -> {
                V1ApiException ex = (V1ApiException) e;
                assertThat(ex.getCode()).isEqualTo(V1ErrorCode.AI_AUTH_FAILED);
                assertThat(ex.getDetails().toString()).doesNotContain("AIzaSySecretKey1234567890");
            });

        // 3 -> 403 Permission denied
        assertThatThrownBy(() -> client.generateStructuredJson("s", "{}", Map.of()))
            .isInstanceOf(V1ApiException.class)
            .extracting(e -> ((V1ApiException) e).getCode())
            .isEqualTo(V1ErrorCode.AI_AUTH_FAILED);

        // 4 -> 404 Model/endpoint not found
        assertThatThrownBy(() -> client.generateStructuredJson("s", "{}", Map.of()))
            .isInstanceOf(V1ApiException.class)
            .extracting(e -> ((V1ApiException) e).getCode())
            .isEqualTo(V1ErrorCode.AI_MODEL_NOT_FOUND);

        // 5 -> 429 Rate limited
        assertThatThrownBy(() -> client.generateStructuredJson("s", "{}", Map.of()))
            .isInstanceOf(V1ApiException.class)
            .extracting(e -> ((V1ApiException) e).getCode())
            .isEqualTo(V1ErrorCode.AI_RATE_LIMITED);

        // 6 & 7 -> 503 retried once -> AI_PROVIDER_UNAVAILABLE with provider_error_message
        assertThatThrownBy(() -> client.generateStructuredJson("s", "{}", Map.of()))
            .isInstanceOf(V1ApiException.class)
            .satisfies(e -> {
                V1ApiException ex = (V1ApiException) e;
                assertThat(ex.getCode()).isEqualTo(V1ErrorCode.AI_PROVIDER_UNAVAILABLE);
                assertThat(ex.getDetails()).containsEntry("provider_status", 503);
                assertThat(ex.getDetails()).containsEntry("provider_error_status", "UNAVAILABLE");
            });
        assertThat(callCount.get()).isEqualTo(7);

        // 8 -> Empty steps -> AI_INVALID_RESPONSE
        assertThatThrownBy(() -> client.generateStructuredJson("s", "{}", Map.of()))
            .isInstanceOf(V1ApiException.class)
            .extracting(e -> ((V1ApiException) e).getCode())
            .isEqualTo(V1ErrorCode.AI_INVALID_RESPONSE);

        // 9 -> Oversized response -> AI_INVALID_RESPONSE
        assertThatThrownBy(() -> client.generateStructuredJson("s", "{}", Map.of()))
            .isInstanceOf(V1ApiException.class)
            .extracting(e -> ((V1ApiException) e).getCode())
            .isEqualTo(V1ErrorCode.AI_INVALID_RESPONSE);

        // 10 -> Timeout -> AI_PROVIDER_UNAVAILABLE
        properties.setMaxRetries(0);
        properties.setTimeoutMs(1_000);
        RestGeminiClient fastTimeoutClient = new RestGeminiClient(properties, objectMapper);
        assertThatThrownBy(() -> fastTimeoutClient.generateStructuredJson("s", "{}", Map.of()))
            .isInstanceOf(V1ApiException.class)
            .satisfies(e -> {
                V1ApiException ex = (V1ApiException) e;
                assertThat(ex.getCode()).isEqualTo(V1ErrorCode.AI_PROVIDER_UNAVAILABLE);
                assertThat(ex.getDetails()).containsEntry("failure_type", "TIMEOUT");
            });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "GEMINI_API_KEY", matches = ".+")
    @DisplayName("Developer-only live Gemini Interactions API smoke test with synthetic prompt (no spreadsheet data)")
    void testLiveGeminiConnectionSmoke() throws Exception {
        GeminiProperties liveProps = new GeminiProperties();
        liveProps.setEnabled(true);
        liveProps.setApiKey(System.getenv("GEMINI_API_KEY"));
        liveProps.setModel(System.getenv().getOrDefault("GEMINI_MODEL", "gemini-3.8-flash"));
        liveProps.setApiVersion(System.getenv().getOrDefault("GEMINI_API_VERSION", "v1beta"));
        liveProps.setStore(false);

        RestGeminiClient liveClient = new RestGeminiClient(liveProps, objectMapper);
        Map<String, Object> schema = Map.of(
            "type", "object",
            "properties", Map.of("message", Map.of("type", "string")),
            "required", List.of("message")
        );

        String json = liveClient.generateStructuredJson(
            "Return only valid JSON matching the requested schema.",
            "Return a JSON object with one property: message = \"DataMap Gemini connection successful\".",
            schema
        );

        JsonNode parsed = objectMapper.readTree(json);
        assertThat(parsed.path("message").asText()).contains("DataMap Gemini connection successful");
    }

    private void writeError(com.sun.net.httpserver.HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void writeOk(com.sun.net.httpserver.HttpExchange exchange, String json) throws IOException {
        writeError(exchange, 200, json);
    }
}
