package com.datamap.v1;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.datamap.engine.checksum.VerhoeffChecksum;
import com.datamap.v1.ai.GeminiClient;
import com.datamap.v1.ai.GeminiProperties;
import com.datamap.v1.exception.V1ApiException;
import com.datamap.v1.exception.V1ErrorCode;
import com.datamap.v1.persistence.ReleaseReceiptEntity;
import com.datamap.v1.persistence.ReleaseReceiptJpaRepository;
import com.datamap.v1.storage.SessionStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration & privacy tests for the optional Gemini AI layer:
 * - No live Gemini API calls (uses deterministic stub GeminiClient)
 * - Consent enforcement, caching, cache invalidation, and session purge cleanup
 * - Canary PII zero-leak verification across AI request payloads, logs, and PostgreSQL receipts
 * - Resilience: AI outage never affects deterministic scan, linkage, or release verdict
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class V1AiIntegrationAndPrivacyTest {

    @TestConfiguration
    static class StubGeminiConfig {
        @Bean
        @Primary
        StubGeminiClient stubGeminiClient() {
            return new StubGeminiClient();
        }
    }

    static class StubGeminiClient implements GeminiClient {
        final AtomicInteger callCount = new AtomicInteger();
        final List<String> capturedPayloads = new ArrayList<>();
        volatile Function<String, String> responder = payload -> "{}";

        void reset() {
            callCount.set(0);
            capturedPayloads.clear();
            responder = payload -> "{}";
        }

        @Override
        public String generateStructuredJson(String systemInstruction, String userPayloadJson, Map<String, Object> schema) {
            callCount.incrementAndGet();
            capturedPayloads.add(userPayloadJson);
            return responder.apply(userPayloadJson);
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private GeminiProperties geminiProperties;

    @Autowired
    private StubGeminiClient stubGeminiClient;

    @Autowired
    private SessionStore sessionStore;

    @Autowired
    private ReleaseReceiptJpaRepository receiptJpaRepository;

    private HttpClient http;
    private Logger rootLogger;
    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void setUp() {
        receiptJpaRepository.deleteAll();
        stubGeminiClient.reset();
        geminiProperties.setEnabled(true);
        geminiProperties.setApiKey("SECRET_GEMINI_API_KEY_CANARY_9988");
        geminiProperties.setModel("gemini-4-hydrogen");

        http = HttpClient.newHttpClient();
        rootLogger = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        logAppender = new ListAppender<>();
        logAppender.start();
        rootLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        geminiProperties.setEnabled(false);
        geminiProperties.setApiKey("");
        if (rootLogger != null && logAppender != null) {
            rootLogger.detachAppender(logAppender);
            logAppender.stop();
        }
    }

    @Test
    @DisplayName("AI requires consent, never receives raw canary values, caches per session, invalidates on file change, and cleans up on purge")
    void testEndToEndAiPrivacyConsentCacheAndPurge() throws Exception {
        // 1. /ai/status never exposes the API key
        HttpResponse<String> statusRes = get("/api/v1/ai/status");
        assertThat(statusRes.statusCode()).isEqualTo(200);
        assertThat(statusRes.body()).doesNotContain("SECRET_GEMINI_API_KEY_CANARY_9988");
        assertThat(objectMapper.readTree(statusRes.body()).get("enabled").asBoolean()).isTrue();
        assertThat(objectMapper.readTree(statusRes.body()).get("configured").asBoolean()).isTrue();
        assertThat(objectMapper.readTree(statusRes.body()).get("store_disabled").asBoolean()).isTrue();

        // 2. Upload synthetic dataset containing strict secret canaries
        String canaryAadhaar = "89997766554" + VerhoeffChecksum.calculateCheckDigit("89997766554");
        String canaryPan = "ZZZPK9876Q";
        String canaryPhone = "9876501999";
        String canaryEmail = "ai.canary.secret@univ.example.in";
        String canaryName = "AiCanarySecretPerson";
        String canaryUsn = "9ZZ99CAN00";
        String canaryRemarks = "FREE_TEXT_CANARY_8877 call 9876501999";
        String canaryPurpose = "CANARY_PURPOSE_TEXT_ONLY_LOCAL";

        StringBuilder csv1 = new StringBuilder("usn,student_name,citizen_reference,aadhaar_no,pan_no,mobile,email,department,batch\n");
        StringBuilder csv2 = new StringBuilder("usn,department,scheme,amount_inr,remarks\n");
        for (int i = 0; i < 6; i++) {
            String usn = (i == 0) ? canaryUsn : "9ZZ99CAN0" + i;
            String ad = (i == 0) ? canaryAadhaar : "8999776655" + i + VerhoeffChecksum.calculateCheckDigit("8999776655" + i);
            csv1.append(String.join(",",
                usn,
                i == 0 ? canaryName : "Student" + i,
                "CIT-REF-" + i,
                ad,
                i == 0 ? canaryPan : "ABCPK123" + i + "F",
                i == 0 ? canaryPhone : "987650199" + i,
                i == 0 ? canaryEmail : "s" + i + "@univ.example.in",
                "CANARY_DEPT_AI",
                "2024"
            )).append("\n");
            csv2.append(String.join(",",
                usn,
                "CANARY_DEPT_AI",
                "MeritScheme",
                String.valueOf(25000 + i * 1000),
                i == 0 ? canaryRemarks : "Note " + i
            )).append("\n");
        }

        String sid = createSession();
        assertThat(postMultipart("/api/v1/sessions/" + sid + "/files", List.of(
            new FilePart("files", "canary_adm_secret.csv", "text/csv", csv1.toString().getBytes(StandardCharsets.UTF_8)),
            new FilePart("files", "canary_sch_secret.csv", "text/csv", csv2.toString().getBytes(StandardCharsets.UTF_8))
        )).statusCode()).isEqualTo(201);
        assertThat(postJson("/api/v1/sessions/" + sid + "/scan", null).statusCode()).isEqualTo(200);

        // 3. AI call without consent must fail with 428 AI_CONSENT_REQUIRED and NEVER invoke Gemini
        HttpResponse<String> noConsentRes = postJson(
            "/api/v1/sessions/" + sid + "/ai/analyze",
            "{\"scope\":\"SCAN\",\"consent_granted\":false}"
        );
        assertThat(noConsentRes.statusCode()).isEqualTo(428);
        assertThat(objectMapper.readTree(noConsentRes.body()).get("code").asText()).isEqualTo("AI_CONSENT_REQUIRED");
        assertThat(stubGeminiClient.callCount.get()).isZero();

        // 4. AI SCAN analysis with consent
        stubGeminiClient.responder = payload -> """
            {
              "summary": "Citizen reference should be reviewed manually.",
              "semantic_suggestions": [
                {
                  "column_ref": "f1:c_3",
                  "suggested_category": "POSSIBLE_PERSONAL_IDENTIFIER",
                  "confidence": "MEDIUM",
                  "reason": "The header citizen_reference suggests a person-level identifier.",
                  "recommended_action": "REVIEW"
                }
              ],
              "column_explanations": [
                {
                  "column_ref": "f1:c_4",
                  "explanation": "Flagged deterministically as Aadhaar via Verhoeff checksum."
                }
              ],
              "combination_risks": ["Department and batch together can narrow groups."]
            }
            """;

        HttpResponse<String> aiScan1 = postJson(
            "/api/v1/sessions/" + sid + "/ai/analyze",
            "{\"scope\":\"SCAN\",\"consent_granted\":true}"
        );
        assertThat(aiScan1.statusCode()).isEqualTo(200);
        JsonNode aiScanJson = objectMapper.readTree(aiScan1.body());
        assertThat(aiScanJson.get("cached").asBoolean()).isFalse();
        assertThat(aiScanJson.get("scan_insights").get("semantic_suggestions").get(0).get("source").asText()).isEqualTo("AI_SUGGESTION");
        assertThat(aiScanJson.get("scan_insights").get("semantic_suggestions").get(0).get("verified").asBoolean()).isFalse();
        assertThat(stubGeminiClient.callCount.get()).isEqualTo(1);

        // Second identical call hits in-memory session cache without calling Gemini again
        HttpResponse<String> aiScan2 = postJson(
            "/api/v1/sessions/" + sid + "/ai/analyze",
            "{\"scope\":\"SCAN\"}"
        );
        assertThat(aiScan2.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(aiScan2.body()).get("cached").asBoolean()).isTrue();
        assertThat(stubGeminiClient.callCount.get()).isEqualTo(1);

        // 5. Link & AI LINK_RISK (with replay)
        assertThat(postJson("/api/v1/sessions/" + sid + "/link", null).statusCode()).isEqualTo(200);
        stubGeminiClient.responder = payload -> """
            {
              "linkage_summary": "The two files join via usn.",
              "k_anonymity_explanation": "k represents minimum equivalence group size.",
              "small_groups_and_unique_rows_explanation": "Small groups can be singled out.",
              "replay_explanation": "Revealing department shrinks the pool."
            }
            """;
        HttpResponse<String> aiLinkRes = postJson(
            "/api/v1/sessions/" + sid + "/ai/analyze",
            "{\"scope\":\"LINK_RISK\",\"replay\":{\"target\":{\"file_id\":\"f1\",\"row_ref\":\"r_0\"},\"facts\":[\"department\"]}}"
        );
        assertThat(aiLinkRes.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(aiLinkRes.body()).get("link_risk_insights").get("replay_explanation").asText())
            .contains("pool");

        // 6. Purpose & AI PURPOSE_RECOMMENDATIONS
        HttpResponse<String> purposeRes = putJson(
            "/api/v1/sessions/" + sid + "/purpose",
            "{\"file_id\":\"f2\",\"recipient_type\":\"external_research\",\"purpose_text\":\"" + canaryPurpose + "\",\"needed_fields\":[\"department\",\"scheme\",\"amount_inr\"]}"
        );
        assertThat(purposeRes.statusCode()).isEqualTo(200);

        stubGeminiClient.responder = payload -> """
            {
              "summary": "Drop usn and generalize amount_inr.",
              "recommendations": [
                {
                  "column_ref": "f2:c_1",
                  "recommended_transform": "DROP",
                  "priority": "HIGH",
                  "reason": "usn is a cross-file join key.",
                  "privacy_improvement": "Prevents cross-file re-identification.",
                  "utility_tradeoff": "Removes record-level linkage."
                },
                {
                  "column_ref": "f2:c_4",
                  "recommended_transform": "GENERALIZE_NUMBER",
                  "priority": "MEDIUM",
                  "reason": "Exact amounts can uniquely identify recipients.",
                  "privacy_improvement": "Increases equivalence class sizes.",
                  "utility_tradeoff": "Reduces exact currency precision.",
                  "band": 20000
                }
              ]
            }
            """;
        HttpResponse<String> aiPurposeRes = postJson(
            "/api/v1/sessions/" + sid + "/ai/analyze",
            "{\"scope\":\"PURPOSE_RECOMMENDATIONS\",\"file_id\":\"f2\",\"recipient_type\":\"external_research\",\"needed_fields\":[\"department\",\"scheme\",\"amount_inr\"]}"
        );
        assertThat(aiPurposeRes.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(aiPurposeRes.body()).get("purpose_insights").get("recommendations").size()).isEqualTo(2);

        // Verify zero canary values, filenames, purpose text, or session IDs ever entered Gemini payloads!
        List<String> forbiddenInAiPayload = List.of(
            canaryAadhaar, canaryPan, canaryPhone, canaryEmail, canaryName, canaryUsn,
            canaryRemarks, "FREE_TEXT_CANARY_8877", "CIT-REF-0", "CANARY_DEPT_AI",
            "canary_adm_secret.csv", "canary_sch_secret.csv", canaryPurpose, sid, "SECRET_GEMINI_API_KEY_CANARY_9988"
        );
        for (String payload : stubGeminiClient.capturedPayloads) {
            for (String secret : forbiddenInAiPayload) {
                assertThat(payload).as("Gemini payload must never contain %s", secret).doesNotContain(secret);
            }
        }

        // 7. Export deterministic release & verify PostgreSQL receipt has NO AI prompt/response data and verdict is deterministic
        HttpResponse<String> exportRes = postJson("/api/v1/sessions/" + sid + "/exports", "{}");
        assertThat(exportRes.statusCode()).isEqualTo(201);
        List<ReleaseReceiptEntity> receipts = receiptJpaRepository.findAll();
        assertThat(receipts).hasSize(1);
        assertThat(receipts.get(0).getReceiptJson())
            .doesNotContain("Citizen reference should be reviewed")
            .doesNotContain("SECRET_GEMINI_API_KEY_CANARY_9988");

        // 8. Uploading another file invalidates cached AI insights
        assertThat(postMultipart("/api/v1/sessions/" + sid + "/files", List.of(
            new FilePart("files", "third.csv", "text/csv", "col_a\nval1\n".getBytes(StandardCharsets.UTF_8))
        )).statusCode()).isEqualTo(201);
        HttpResponse<String> aiAfterUpload = get("/api/v1/sessions/" + sid + "/ai");
        assertThat(aiAfterUpload.statusCode()).isEqualTo(200);
        JsonNode afterUploadNode = objectMapper.readTree(aiAfterUpload.body());
        assertThat(afterUploadNode.get("scan").isNull()).isTrue();
        assertThat(afterUploadNode.get("link_risk").isNull()).isTrue();
        assertThat(afterUploadNode.get("purpose_recommendations").isNull()).isTrue();

        // 9. Session delete purges AI state and returns 404 SESSION_GONE
        assertThat(delete("/api/v1/sessions/" + sid).statusCode()).isEqualTo(204);
        HttpResponse<String> aiAfterDelete = get("/api/v1/sessions/" + sid + "/ai");
        assertThat(aiAfterDelete.statusCode()).isEqualTo(404);
        assertThat(objectMapper.readTree(aiAfterDelete.body()).get("code").asText()).isEqualTo("SESSION_GONE");

        // 10. Logs must never contain the Gemini API key or canary secrets
        String allLogs = logAppender.list.stream()
            .map(ILoggingEvent::getFormattedMessage)
            .reduce("", (a, b) -> a + "\n" + b);
        assertThat(allLogs).doesNotContain("SECRET_GEMINI_API_KEY_CANARY_9988");
        assertThat(allLogs).doesNotContain(canaryAadhaar);
        assertThat(allLogs).doesNotContain(canaryPan);
    }

    @Test
    @DisplayName("AI provider failure does not block deterministic scan, linkage, minimization, or release verdict")
    void testAiOutageDoesNotBreakCoreWorkflow() throws Exception {
        String csv = "usn,department,amount_inr\n1RV22CS001,CSE,25000\n1RV22CS002,CSE,26000\n1RV22CS003,CSE,27000\n";
        String sid = createSession();
        assertThat(postMultipart("/api/v1/sessions/" + sid + "/files", List.of(
            new FilePart("files", "adm.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8))
        )).statusCode()).isEqualTo(201);
        assertThat(postJson("/api/v1/sessions/" + sid + "/scan", null).statusCode()).isEqualTo(200);

        stubGeminiClient.responder = payload -> {
            throw new V1ApiException(V1ErrorCode.AI_PROVIDER_UNAVAILABLE, "Simulated outage", Map.of("reason", "OUTAGE"));
        };
        HttpResponse<String> aiFail = postJson(
            "/api/v1/sessions/" + sid + "/ai/analyze",
            "{\"scope\":\"SCAN\",\"consent_granted\":true}"
        );
        assertThat(aiFail.statusCode()).isEqualTo(503);
        assertThat(objectMapper.readTree(aiFail.body()).get("code").asText()).isEqualTo("AI_PROVIDER_UNAVAILABLE");

        // Core deterministic workflow still succeeds end-to-end
        assertThat(postJson("/api/v1/sessions/" + sid + "/link", null).statusCode()).isEqualTo(200);
        assertThat(putJson(
            "/api/v1/sessions/" + sid + "/purpose",
            "{\"file_id\":\"f1\",\"recipient_type\":\"internal\",\"purpose_text\":\"Department review\",\"needed_fields\":[\"department\",\"amount_inr\"]}"
        ).statusCode()).isEqualTo(200);
        HttpResponse<String> exp = postJson("/api/v1/sessions/" + sid + "/exports", "{}");
        assertThat(exp.statusCode()).isEqualTo(201);
        assertThat(objectMapper.readTree(exp.body()).get("verdict").asText()).isEqualTo("PASSED_TESTED_SCENARIOS");

        // Expiry cleanup removes session + AI state
        sessionStore.expireImmediatelyForTest(sid);
        sessionStore.sweepExpiredSessions();
        assertThat(get("/api/v1/sessions/" + sid + "/ai").statusCode()).isEqualTo(404);
    }

    private String createSession() throws Exception {
        HttpResponse<String> res = postJson("/api/v1/sessions", null);
        assertThat(res.statusCode()).isEqualTo(201);
        return objectMapper.readTree(res.body()).get("session_id").asText();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> delete(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).DELETE().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postJson(String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (body != null) {
            b.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        } else {
            b.POST(HttpRequest.BodyPublishers.noBody());
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> putJson(String path, String body) throws Exception {
        return http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
    }

    private HttpResponse<String> postMultipart(String path, List<FilePart> parts) throws Exception {
        String boundary = "----DataMapBoundary" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        for (FilePart p : parts) {
            baos.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            baos.write(("Content-Disposition: form-data; name=\"" + p.field() + "\"; filename=\"" + p.filename() + "\"\r\n").getBytes(StandardCharsets.UTF_8));
            baos.write(("Content-Type: " + p.contentType() + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            baos.write(p.bytes());
            baos.write("\r\n".getBytes(StandardCharsets.UTF_8));
        }
        baos.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
    }

    private record FilePart(String field, String filename, String contentType, byte[] bytes) {}
}
