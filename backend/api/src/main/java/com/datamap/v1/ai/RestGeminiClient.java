package com.datamap.v1.ai;

import com.datamap.v1.exception.V1ApiException;
import com.datamap.v1.exception.V1ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Java 21 HttpClient implementation for Google Gemini Interactions API
 * (POST /{apiVersion}/interactions, defaulting to /v1beta/interactions).
 * Enforces timeouts, bounded retries with backoff, response-size limits,
 * accurate provider error classification, and zero secret/prompt logging.
 */
@Component
public class RestGeminiClient implements GeminiClient {

    private static final Logger log = LoggerFactory.getLogger(RestGeminiClient.class);
    private static final Pattern API_KEY_PATTERN = Pattern.compile("AIza[0-9A-Za-z\\-_]{16,}");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    private final GeminiProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public RestGeminiClient(GeminiProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(Math.min(10_000, properties.getTimeoutMs())))
            .build();
    }

    @Override
    public String generateStructuredJson(
        String systemInstruction,
        String userPayloadJson,
        Map<String, Object> responseJsonSchema
    ) {
        if (!properties.isEnabled()) {
            throw new V1ApiException(
                V1ErrorCode.AI_DISABLED,
                "AI analysis is disabled by server configuration.",
                Map.of("reason", "AI_DISABLED")
            );
        }
        if (!properties.hasApiKey()) {
            throw new V1ApiException(
                V1ErrorCode.AI_DISABLED,
                "AI analysis is unavailable because no Gemini API key is configured.",
                Map.of("reason", "API_KEY_MISSING")
            );
        }

        byte[] payloadBytes = userPayloadJson.getBytes(StandardCharsets.UTF_8);
        if (payloadBytes.length > properties.getMaxRequestBytes()) {
            throw new V1ApiException(
                V1ErrorCode.AI_REQUEST_TOO_LARGE,
                "Sanitized AI metadata payload exceeds configured request size limit.",
                Map.of("max_bytes", properties.getMaxRequestBytes(), "actual_bytes", payloadBytes.length)
            );
        }

        String requestBody = buildRequestBody(systemInstruction, userPayloadJson, responseJsonSchema);
        String endpointPath = "/" + properties.getApiVersion() + "/interactions";
        URI endpoint = URI.create(properties.getBaseUrl() + endpointPath);
        String providerHost = endpoint.getHost() == null ? "unknown" : endpoint.getHost();

        int attempts = properties.getMaxRetries() + 1;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            long startedAt = System.currentTimeMillis();
            try {
                HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("x-goog-api-key", properties.getApiKey());

                if (properties.getApiRevision() != null && !properties.getApiRevision().isBlank()) {
                    reqBuilder.header("Api-Revision", properties.getApiRevision());
                }

                HttpRequest request = reqBuilder
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                    .build();

                HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
                int status = response.statusCode();
                byte[] bodyBytes = response.body() == null ? new byte[0] : response.body();
                String contentType = response.headers().firstValue("Content-Type").orElse("unknown");
                long elapsedMs = System.currentTimeMillis() - startedAt;

                if (bodyBytes.length > properties.getMaxResponseBytes()) {
                    log.warn(
                        "Gemini response exceeded size limit: host={} path={} model={} bytes={} limit={}",
                        providerHost, endpointPath, properties.getModel(), bodyBytes.length, properties.getMaxResponseBytes()
                    );
                    throw new V1ApiException(
                        V1ErrorCode.AI_INVALID_RESPONSE,
                        "AI provider response exceeded maximum allowed size.",
                        Map.of("max_bytes", properties.getMaxResponseBytes(), "failure_type", "RESPONSE_TOO_LARGE")
                    );
                }

                if (status >= 200 && status < 300) {
                    log.info(
                        "Gemini interaction succeeded: host={} path={} model={} status={} content_type={} elapsed_ms={}",
                        providerHost, endpointPath, properties.getModel(), status, contentType, elapsedMs
                    );
                    return extractStructuredJsonText(new String(bodyBytes, StandardCharsets.UTF_8));
                }

                ProviderErrorInfo errInfo = parseProviderError(new String(bodyBytes, StandardCharsets.UTF_8));
                String failureType = classifyFailureType(status);

                if (status >= 500 && attempt < attempts) {
                    log.warn(
                        "Gemini transient server error: host={} path={} model={} status={} content_type={} provider_status={} msg={} attempt={}/{} elapsed_ms={}",
                        providerHost, endpointPath, properties.getModel(), status, contentType,
                        errInfo.status(), errInfo.message(), attempt, attempts, elapsedMs
                    );
                    sleepBackoff(attempt, endpointPath);
                    continue;
                }

                log.warn(
                    "Gemini request failed: host={} path={} model={} status={} failure_type={} content_type={} provider_status={} provider_code={} msg={} elapsed_ms={}",
                    providerHost, endpointPath, properties.getModel(), status, failureType, contentType,
                    errInfo.status(), errInfo.code(), errInfo.message(), elapsedMs
                );

                throw mapHttpFailure(status, failureType, endpointPath, errInfo);

            } catch (HttpTimeoutException ex) {
                long elapsedMs = System.currentTimeMillis() - startedAt;
                log.warn(
                    "Gemini request timed out: host={} path={} model={} timeout_ms={} elapsed_ms={} exception={} attempt={}/{}",
                    providerHost, endpointPath, properties.getModel(), properties.getTimeoutMs(),
                    elapsedMs, ex.getClass().getSimpleName(), attempt, attempts
                );
                if (attempt < attempts) {
                    sleepBackoff(attempt, endpointPath);
                    continue;
                }
                throw new V1ApiException(
                    V1ErrorCode.AI_PROVIDER_UNAVAILABLE,
                    "Gemini AI request timed out after " + properties.getTimeoutMs() + " ms. Core DataMap features remain available.",
                    buildDiagnosticDetails(null, "TIMEOUT", endpointPath, null)
                );
            } catch (IOException ex) {
                long elapsedMs = System.currentTimeMillis() - startedAt;
                log.warn(
                    "Gemini network failure: host={} path={} model={} elapsed_ms={} exception={} attempt={}/{}",
                    providerHost, endpointPath, properties.getModel(), elapsedMs, ex.getClass().getSimpleName(), attempt, attempts
                );
                if (attempt < attempts) {
                    sleepBackoff(attempt, endpointPath);
                    continue;
                }
                throw new V1ApiException(
                    V1ErrorCode.AI_PROVIDER_UNAVAILABLE,
                    "Could not connect to Gemini AI service (" + ex.getClass().getSimpleName() + ").",
                    buildDiagnosticDetails(null, "NETWORK_ERROR", endpointPath, null)
                );
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new V1ApiException(
                    V1ErrorCode.AI_PROVIDER_UNAVAILABLE,
                    "AI analysis request was interrupted.",
                    buildDiagnosticDetails(null, "INTERRUPTED", endpointPath, null)
                );
            }
        }

        throw new V1ApiException(
            V1ErrorCode.AI_PROVIDER_UNAVAILABLE,
            "Gemini AI service could not complete the request.",
            buildDiagnosticDetails(null, "EXHAUSTED_RETRIES", endpointPath, null)
        );
    }

    private V1ApiException mapHttpFailure(
        int status,
        String failureType,
        String endpointPath,
        ProviderErrorInfo errInfo
    ) {
        Map<String, Object> details = buildDiagnosticDetails(status, failureType, endpointPath, errInfo);
        return switch (status) {
            case 400, 422 -> new V1ApiException(
                V1ErrorCode.AI_PROVIDER_INVALID_REQUEST,
                errInfo.hasMessage()
                    ? "Gemini rejected the AI request or schema (HTTP " + status + "): " + errInfo.message()
                    : "Gemini API rejected the AI request or structured-output schema (HTTP " + status + ").",
                details
            );
            case 401 -> new V1ApiException(
                V1ErrorCode.AI_AUTH_FAILED,
                "Gemini API authentication failed (HTTP 401). Check backend GEMINI_API_KEY configuration.",
                details
            );
            case 403 -> new V1ApiException(
                V1ErrorCode.AI_AUTH_FAILED,
                "Gemini API permission denied (HTTP 403). Verify key restrictions, project, and Gemini API access.",
                details
            );
            case 404 -> new V1ApiException(
                V1ErrorCode.AI_MODEL_NOT_FOUND,
                "Configured Gemini model '" + properties.getModel() + "' or endpoint '" + endpointPath + "' was not found (HTTP 404).",
                details
            );
            case 429 -> new V1ApiException(
                V1ErrorCode.AI_RATE_LIMITED,
                "Gemini API rate limit or free-tier quota exceeded (HTTP 429). Please retry shortly.",
                details
            );
            default -> {
                String msg = (status >= 500 && errInfo.hasMessage())
                    ? "Gemini AI service is temporarily unavailable (HTTP " + status + "): " + errInfo.message()
                    : "Gemini AI service is temporarily unavailable (HTTP " + status + ").";
                yield new V1ApiException(V1ErrorCode.AI_PROVIDER_UNAVAILABLE, msg, details);
            }
        };
    }

    private Map<String, Object> buildDiagnosticDetails(
        Integer status,
        String failureType,
        String endpointPath,
        ProviderErrorInfo errInfo
    ) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("failure_type", failureType);
        details.put("model", properties.getModel());
        details.put("endpoint", endpointPath);
        if (status != null) {
            details.put("provider_status", status);
        }
        if (errInfo != null) {
            if (errInfo.status() != null && !errInfo.status().isBlank()) {
                details.put("provider_error_status", errInfo.status());
            }
            if (errInfo.code() != null) {
                details.put("provider_error_code", errInfo.code());
            }
            if (errInfo.hasMessage()) {
                details.put("provider_error_message", errInfo.message());
            }
        }
        return details;
    }

    private String classifyFailureType(int status) {
        return switch (status) {
            case 400, 422 -> "INVALID_REQUEST";
            case 401 -> "AUTHENTICATION_FAILED";
            case 403 -> "PERMISSION_DENIED";
            case 404 -> "MODEL_OR_ENDPOINT_NOT_FOUND";
            case 429 -> "RATE_LIMITED";
            default -> status >= 500 ? "PROVIDER_SERVER_ERROR" : "UNEXPECTED_STATUS";
        };
    }

    private record ProviderErrorInfo(Integer code, String status, String message) {
        boolean hasMessage() {
            return message != null && !message.isBlank();
        }
    }

    private ProviderErrorInfo parseProviderError(String rawErrorBody) {
        if (rawErrorBody == null || rawErrorBody.isBlank()) {
            return new ProviderErrorInfo(null, null, null);
        }
        try {
            JsonNode root = objectMapper.readTree(rawErrorBody);
            if (root.isArray() && !root.isEmpty()) {
                root = root.get(0);
            }
            JsonNode errNode = root.has("error") ? root.get("error") : root;
            Integer code = errNode.hasNonNull("code") && errNode.get("code").isInt()
                ? errNode.get("code").asInt()
                : null;
            String errStatus = errNode.hasNonNull("status") ? sanitizeErrorText(errNode.get("status").asText(""), 64) : null;
            String errMessage = errNode.hasNonNull("message") ? sanitizeErrorText(errNode.get("message").asText(""), 180) : null;
            return new ProviderErrorInfo(code, errStatus, errMessage);
        } catch (Exception ignored) {
            return new ProviderErrorInfo(null, null, null);
        }
    }

    private String sanitizeErrorText(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw.replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        cleaned = API_KEY_PATTERN.matcher(cleaned).replaceAll("[REDACTED_KEY]");
        cleaned = EMAIL_PATTERN.matcher(cleaned).replaceAll("[REDACTED]");
        if (cleaned.length() > maxLen) {
            cleaned = cleaned.substring(0, maxLen).trim();
        }
        return cleaned.isEmpty() ? null : cleaned;
    }

    private void sleepBackoff(int attempt, String endpointPath) {
        long delayMs = 350L * (1L << Math.min(2, attempt - 1));
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new V1ApiException(
                V1ErrorCode.AI_PROVIDER_UNAVAILABLE,
                "AI analysis request was interrupted.",
                buildDiagnosticDetails(null, "INTERRUPTED", endpointPath, null)
            );
        }
    }

    private String buildRequestBody(
        String systemInstruction,
        String userPayloadJson,
        Map<String, Object> responseJsonSchema
    ) {
        try {
            Map<String, Object> generationConfig = new LinkedHashMap<>();
            if (properties.getThinkingLevel() != null && !properties.getThinkingLevel().isBlank()) {
                generationConfig.put("thinking_level", properties.getThinkingLevel());
            }
            generationConfig.put("max_output_tokens", properties.getMaxOutputTokens());

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", properties.getModel());
            body.put("store", properties.isStore());
            if (systemInstruction != null && !systemInstruction.isBlank()) {
                body.put("system_instruction", systemInstruction);
            }
            body.put("input", userPayloadJson);
            body.put("generation_config", generationConfig);

            if (responseJsonSchema != null && !responseJsonSchema.isEmpty()) {
                Map<String, Object> responseFormat = new LinkedHashMap<>();
                responseFormat.put("type", "text");
                responseFormat.put("mime_type", "application/json");
                responseFormat.put("schema", responseJsonSchema);
                body.put("response_format", responseFormat);
            }

            return objectMapper.writeValueAsString(body);
        } catch (Exception ex) {
            throw new V1ApiException(
                V1ErrorCode.AI_ANALYSIS_FAILED,
                "Failed to serialize AI analysis request.",
                Map.of("reason", "SERIALIZATION_ERROR")
            );
        }
    }

    String extractStructuredJsonText(String rawProviderResponse) {
        try {
            JsonNode root = objectMapper.readTree(rawProviderResponse);
            String status = root.path("status").asText("");
            if ("failed".equalsIgnoreCase(status) || "cancelled".equalsIgnoreCase(status)) {
                String msg = root.path("error").path("message").asText("");
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("interaction_status", status);
                if (!msg.isBlank()) {
                    details.put("provider_error_message", sanitizeErrorText(msg, 180));
                }
                throw new V1ApiException(
                    V1ErrorCode.AI_ANALYSIS_FAILED,
                    "Gemini interaction did not complete successfully (status=" + status + ").",
                    details
                );
            }

            StringBuilder combined = new StringBuilder();
            JsonNode steps = root.path("steps");
            if (steps.isArray()) {
                for (JsonNode step : steps) {
                    if ("model_output".equals(step.path("type").asText())) {
                        JsonNode content = step.path("content");
                        if (content.isArray()) {
                            for (JsonNode part : content) {
                                if ("text".equals(part.path("type").asText()) && part.hasNonNull("text")) {
                                    combined.append(part.get("text").asText());
                                }
                            }
                        }
                    }
                }
            }

            String text = stripOptionalJsonFence(combined.toString().trim());
            if (text.isEmpty()) {
                throw new V1ApiException(
                    V1ErrorCode.AI_INVALID_RESPONSE,
                    "Gemini response did not include structured JSON output in steps[].",
                    Map.of("reason", "EMPTY_OUTPUT")
                );
            }
            return text;
        } catch (V1ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new V1ApiException(
                V1ErrorCode.AI_INVALID_RESPONSE,
                "Gemini response could not be parsed.",
                Map.of("reason", "MALFORMED_PROVIDER_ENVELOPE")
            );
        }
    }

    private String stripOptionalJsonFence(String text) {
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            int lastFence = text.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return text.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return text;
    }
}
