package com.datamap.v1;

import com.datamap.engine.checksum.VerhoeffChecksum;
import com.datamap.v1.filter.V1HeadersFilter;
import com.datamap.v1.persistence.ReleaseReceiptJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
class V1OutlierPiiDetectionIntegrationTest {

    private static final String[] DEPTS = {"CSE", "ME", "IS", "EC", "BT"};
    private static final String[] BATCHES = {"2022", "2023", "2024"};

    @Autowired
    private WebApplicationContext wac;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private V1HeadersFilter v1HeadersFilter;

    @Autowired
    private ReleaseReceiptJpaRepository receiptJpaRepository;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        receiptJpaRepository.deleteAll();
        mockMvc = MockMvcBuilders.webAppContextSetup(wac)
            .addFilters(v1HeadersFilter)
            .build();
    }

    @Test
    @DisplayName("Single leaked Verhoeff-valid Aadhaar past row 200 in innocent column is flagged, masked in preview/export, and blocked from keep/merge_rare")
    void testSingleRowAadhaarOutlierBeyondSampleWindow() throws Exception {
        String base = "23456789012";
        String leakedAadhaar = base + VerhoeffChecksum.calculateCheckDigit(base);
        String last4 = leakedAadhaar.substring(leakedAadhaar.length() - 4);

        StringBuilder csv = new StringBuilder("record_id,department,batch\n");
        for (int i = 0; i < 250; i++) {
            String dept = (i == 230) ? leakedAadhaar : DEPTS[i % DEPTS.length];
            String batch = BATCHES[i % BATCHES.length];
            csv.append("REC").append(1000 + i).append(',')
                .append(dept).append(',')
                .append(batch).append('\n');
        }

        String sid = createSessionAndUpload("records.csv", csv.toString());

        MvcResult scanRes = mockMvc.perform(post("/api/v1/sessions/" + sid + "/scan"))
            .andExpect(status().isOk())
            .andReturn();
        String scanBody = scanRes.getResponse().getContentAsString();
        assertThat(scanBody).doesNotContain(leakedAadhaar);

        JsonNode scanJson = objectMapper.readTree(scanBody);
        JsonNode deptFinding = findCol(scanJson.get("findings"), "f1", "department");
        assertThat(deptFinding.get("flagged").asBoolean()).isTrue();
        assertThat(deptFinding.get("label").asText()).isEqualTo("outlier_pii");
        assertThat(deptFinding.get("confidence").asText()).isEqualTo("medium");
        assertThat(deptFinding.get("reasons").toString()).contains("outlier_cell_pii");
        assertThat(deptFinding.get("hit_counts").get("aadhaar").asInt()).isEqualTo(1);
        assertThat(deptFinding.get("masked_sample").asText()).isEqualTo("XXXX-XXXX-" + last4);

        // Link + Preview (preview requires LINKED state and masks outlier_pii columns without leaking raw Aadhaar)
        mockMvc.perform(post("/api/v1/sessions/" + sid + "/link")).andExpect(status().isOk());
        MvcResult previewRes = mockMvc.perform(get("/api/v1/sessions/" + sid + "/files/f1/preview?limit=5"))
            .andExpect(status().isOk())
            .andReturn();
        String previewBody = previewRes.getResponse().getContentAsString();
        assertThat(previewBody).doesNotContain(leakedAadhaar);
        JsonNode previewJson = objectMapper.readTree(previewBody);
        assertThat(findPreviewCol(previewJson.get("columns"), "department").get("display").asText())
            .isEqualTo("masked");

        // Purpose Lock flags department as blocking direct identifier
        String purposeBody = """
            {
              "file_id": "f1",
              "recipient_type": "external_research",
              "purpose_text": "Department enrollment count by academic batch",
              "needed_fields": ["department", "batch"]
            }
            """;
        MvcResult purposeRes = mockMvc.perform(put("/api/v1/sessions/" + sid + "/purpose")
                .contentType(MediaType.APPLICATION_JSON)
                .content(purposeBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.verdict").value("NEEDS_CHANGES"))
            .andReturn();
        JsonNode purposeJson = objectMapper.readTree(purposeRes.getResponse().getContentAsString());
        assertThat(purposeJson.get("issues").toString()).contains("OUTLIER_PII_DETECTED");
        assertThat(purposeJson.get("issues").toString()).doesNotContain("NEEDED_FIELD_FORCED_DROP");
        JsonNode deptProposal = findTransformCol(purposeJson.get("proposed_transforms"), "department");
        assertThat(deptProposal.get("op").asText()).isEqualTo("mask");
        assertThat(deptProposal.get("reason").asText()).isEqualTo("outlier_cell_pii_mask");

        // Exporting the auto-recommended plan ({}) shares department cleanly with leaked cell masked
        MvcResult autoExportRes = mockMvc.perform(post("/api/v1/sessions/" + sid + "/exports")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verdict").value("PASSED_TESTED_SCENARIOS"))
            .andExpect(jsonPath("$.after_metrics.direct_identifier_columns").value(0))
            .andReturn();
        String autoEid = objectMapper.readTree(autoExportRes.getResponse().getContentAsString())
            .get("export_id").asText();
        String autoCsv = mockMvc.perform(get("/api/v1/sessions/" + sid + "/exports/" + autoEid + "/download"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(autoCsv).contains("CSE");
        assertThat(autoCsv).contains("XXXX-XXXX-" + last4);
        assertThat(autoCsv).doesNotContain(leakedAadhaar);

        // Reject KEEP on outlier_pii column
        String keepPlan = """
            {
              "transforms": [
                { "column": "record_id", "op": "drop", "params": {} },
                { "column": "department", "op": "keep", "params": {} },
                { "column": "batch", "op": "keep", "params": {} }
              ],
              "format": "csv"
            }
            """;
        mockMvc.perform(post("/api/v1/sessions/" + sid + "/exports")
                .contentType(MediaType.APPLICATION_JSON)
                .content(keepPlan))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("PLAN_INVALID"))
            .andExpect(jsonPath("$.details.reason").value("IDENTIFIER_MUST_BE_DROPPED_OR_MASKED"));

        // Reject MERGE_RARE on outlier_pii column
        String mergeRarePlan = """
            {
              "transforms": [
                { "column": "record_id", "op": "drop", "params": {} },
                { "column": "department", "op": "merge_rare", "params": { "min_count": 5, "label": "Other" } },
                { "column": "batch", "op": "keep", "params": {} }
              ],
              "format": "csv"
            }
            """;
        mockMvc.perform(post("/api/v1/sessions/" + sid + "/exports")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mergeRarePlan))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("PLAN_INVALID"))
            .andExpect(jsonPath("$.details.reason").value("IDENTIFIER_MUST_BE_DROPPED_OR_MASKED"));

        // MASK on outlier_pii column masks the single leaked cell, keeps CSE/ME, and passes DETECTION_RERUN
        String maskPlan = """
            {
              "transforms": [
                { "column": "record_id", "op": "drop", "params": {} },
                { "column": "department", "op": "mask", "params": {} },
                { "column": "batch", "op": "keep", "params": {} }
              ],
              "format": "csv"
            }
            """;
        MvcResult maskExportRes = mockMvc.perform(post("/api/v1/sessions/" + sid + "/exports")
                .contentType(MediaType.APPLICATION_JSON)
                .content(maskPlan))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verdict").value("PASSED_TESTED_SCENARIOS"))
            .andExpect(jsonPath("$.after_metrics.direct_identifier_columns").value(0))
            .andReturn();
        String maskEid = objectMapper.readTree(maskExportRes.getResponse().getContentAsString())
            .get("export_id").asText();

        mockMvc.perform(get("/api/v1/sessions/" + sid + "/exports/" + maskEid + "/receipt?format=json"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tests_run[0].id").value("DETECTION_RERUN"))
            .andExpect(jsonPath("$.tests_run[0].result").value("PASS"));

        String maskedCsv = mockMvc.perform(get("/api/v1/sessions/" + sid + "/exports/" + maskEid + "/download"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(maskedCsv).contains("CSE");
        assertThat(maskedCsv).contains("ME");
        assertThat(maskedCsv).contains("XXXX-XXXX-" + last4);
        assertThat(maskedCsv).doesNotContain(leakedAadhaar);

        // DROP on outlier_pii column also succeeds and never includes raw Aadhaar
        String dropPlan = """
            {
              "transforms": [
                { "column": "record_id", "op": "drop", "params": {} },
                { "column": "department", "op": "drop", "params": {} },
                { "column": "batch", "op": "keep", "params": {} }
              ],
              "format": "csv"
            }
            """;
        MvcResult dropExportRes = mockMvc.perform(post("/api/v1/sessions/" + sid + "/exports")
                .contentType(MediaType.APPLICATION_JSON)
                .content(dropPlan))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verdict").value("PASSED_TESTED_SCENARIOS"))
            .andExpect(jsonPath("$.after_metrics.direct_identifier_columns").value(0))
            .andReturn();
        String dropEid = objectMapper.readTree(dropExportRes.getResponse().getContentAsString())
            .get("export_id").asText();

        String droppedCsv = mockMvc.perform(get("/api/v1/sessions/" + sid + "/exports/" + dropEid + "/download"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(droppedCsv).doesNotContain("department");
        assertThat(droppedCsv).doesNotContain(leakedAadhaar);
    }

    @Test
    @DisplayName("Outlier PAN, embedded mobile, and email leaks past row 200 are redacted by mask while invalid-Verhoeff 12-digit codes stay clear")
    void testAllOutlierPiiTypesAndNonVerhoeffGuard() throws Exception {
        StringBuilder csv = new StringBuilder("record_id,department,ref_code,batch\n");
        for (int i = 0; i < 250; i++) {
            String dept = switch (i) {
                case 210 -> "ABCPK1234F";
                case 220 -> "CSE (9876543210)";
                case 240 -> "leak@example.com";
                default -> DEPTS[i % DEPTS.length];
            };
            String refBase = "234567890" + String.format("%02d", i % 90);
            int invalidDigit = (VerhoeffChecksum.calculateCheckDigit(refBase) + 1) % 10;
            String invalid12DigitCode = refBase + invalidDigit;

            csv.append("EMP").append(1000 + i).append(',')
                .append(dept).append(',')
                .append(invalid12DigitCode).append(',')
                .append(BATCHES[i % BATCHES.length]).append('\n');
        }

        String sid = createSessionAndUpload("staff.csv", csv.toString());

        MvcResult scanRes = mockMvc.perform(post("/api/v1/sessions/" + sid + "/scan"))
            .andExpect(status().isOk())
            .andReturn();
        String scanBody = scanRes.getResponse().getContentAsString();
        assertThat(scanBody).doesNotContain("ABCPK1234F");
        assertThat(scanBody).doesNotContain("9876543210");
        assertThat(scanBody).doesNotContain("leak@example.com");

        JsonNode findings = objectMapper.readTree(scanBody).get("findings");
        JsonNode deptFinding = findCol(findings, "f1", "department");
        assertThat(deptFinding.get("flagged").asBoolean()).isTrue();
        assertThat(deptFinding.get("label").asText()).isEqualTo("outlier_pii");
        assertThat(deptFinding.get("hit_counts").get("pan").asInt()).isEqualTo(1);
        assertThat(deptFinding.get("hit_counts").get("phone").asInt()).isEqualTo(1);
        assertThat(deptFinding.get("hit_counts").get("email").asInt()).isEqualTo(1);

        JsonNode refFinding = findCol(findings, "f1", "ref_code");
        assertThat(refFinding.get("flagged").asBoolean()).isFalse();

        mockMvc.perform(post("/api/v1/sessions/" + sid + "/link")).andExpect(status().isOk());
        String purposeBody = """
            {
              "file_id": "f1",
              "recipient_type": "external_research",
              "purpose_text": "Department headcount per batch",
              "needed_fields": ["department", "batch"]
            }
            """;
        mockMvc.perform(put("/api/v1/sessions/" + sid + "/purpose")
                .contentType(MediaType.APPLICATION_JSON)
                .content(purposeBody))
            .andExpect(status().isOk());

        String maskPlan = """
            {
              "transforms": [
                { "column": "record_id", "op": "drop", "params": {} },
                { "column": "department", "op": "mask", "params": {} },
                { "column": "ref_code", "op": "drop", "params": {} },
                { "column": "batch", "op": "keep", "params": {} }
              ],
              "format": "csv"
            }
            """;
        MvcResult exportRes = mockMvc.perform(post("/api/v1/sessions/" + sid + "/exports")
                .contentType(MediaType.APPLICATION_JSON)
                .content(maskPlan))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verdict").value("PASSED_TESTED_SCENARIOS"))
            .andExpect(jsonPath("$.after_metrics.direct_identifier_columns").value(0))
            .andReturn();
        String eid = objectMapper.readTree(exportRes.getResponse().getContentAsString())
            .get("export_id").asText();

        String maskedCsv = mockMvc.perform(get("/api/v1/sessions/" + sid + "/exports/" + eid + "/download"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(maskedCsv).contains("XXXXXX234F");
        assertThat(maskedCsv).contains("CSE (XXXXXX3210)");
        assertThat(maskedCsv).contains("l***@example.com");
        assertThat(maskedCsv).contains("CSE");
        assertThat(maskedCsv).contains("ME");
        assertThat(maskedCsv).doesNotContain("ABCPK1234F");
        assertThat(maskedCsv).doesNotContain("9876543210");
        assertThat(maskedCsv).doesNotContain("leak@example.com");
    }

    private String createSessionAndUpload(String filename, String csvContent) throws Exception {
        String sid = objectMapper.readTree(
            mockMvc.perform(post("/api/v1/sessions")).andReturn().getResponse().getContentAsString()
        ).get("session_id").asText();

        mockMvc.perform(multipart("/api/v1/sessions/" + sid + "/files")
                .file(new MockMultipartFile("files", filename, "text/csv", csvContent.getBytes(StandardCharsets.UTF_8))))
            .andExpect(status().isCreated());
        return sid;
    }

    private JsonNode findCol(JsonNode findings, String fileId, String col) {
        for (JsonNode n : findings) {
            if (fileId.equals(n.get("file_id").asText()) && col.equals(n.get("column").asText())) {
                return n;
            }
        }
        throw new AssertionError("Missing finding for " + fileId + "." + col);
    }

    private JsonNode findPreviewCol(JsonNode columns, String col) {
        for (JsonNode n : columns) {
            if (col.equals(n.get("name").asText())) {
                return n;
            }
        }
        throw new AssertionError("Missing preview column " + col);
    }

    private JsonNode findTransformCol(JsonNode transforms, String col) {
        for (JsonNode n : transforms) {
            if (col.equals(n.get("column").asText())) {
                return n;
            }
        }
        throw new AssertionError("Missing transform proposal for " + col);
    }
}
