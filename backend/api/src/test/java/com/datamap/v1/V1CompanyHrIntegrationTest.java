package com.datamap.v1;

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
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
class V1CompanyHrIntegrationTest {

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
    @DisplayName("Company HR 3-file flow detects HR IDs, discovers cross-file joins & HR QIs, enforces department isolation, and exports safely")
    void testCompanyHrEndToEndWithDepartmentIsolation() throws Exception {
        Path hrDir = resolveHrSamplesDir();
        byte[] empBytes = Files.readAllBytes(hrDir.resolve("employees_master.csv"));
        byte[] payBytes = Files.readAllBytes(hrDir.resolve("payroll_compensation.csv"));
        byte[] benBytes = Files.readAllBytes(hrDir.resolve("hr_benefits_notes.csv"));

        String sid = objectMapper.readTree(
            mockMvc.perform(post("/api/v1/sessions")).andReturn().getResponse().getContentAsString()
        ).get("session_id").asText();

        mockMvc.perform(multipart("/api/v1/sessions/" + sid + "/files")
                .file(new MockMultipartFile("files", "employees_master.csv", "text/csv", empBytes))
                .file(new MockMultipartFile("files", "payroll_compensation.csv", "text/csv", payBytes))
                .file(new MockMultipartFile("files", "hr_benefits_notes.csv", "text/csv", benBytes)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.files.length()").value(3));

        MvcResult scanRes = mockMvc.perform(post("/api/v1/sessions/" + sid + "/scan"))
            .andExpect(status().isOk())
            .andReturn();
        String scanBody = scanRes.getResponse().getContentAsString();
        JsonNode findings = objectMapper.readTree(scanBody).get("findings");

        assertThat(findCol(findings, "f1", "emp_id").get("label").asText()).isEqualTo("employee_id");
        assertThat(findCol(findings, "f1", "emp_name").get("label").asText()).isEqualTo("name");
        assertThat(findCol(findings, "f1", "aadhaar_no").get("label").asText()).isEqualTo("aadhaar");
        assertThat(findCol(findings, "f2", "staff_code").get("label").asText()).isEqualTo("employee_id");
        assertThat(findCol(findings, "f2", "uan_no").get("label").asText()).isEqualTo("uan");
        assertThat(findCol(findings, "f2", "uan_no").get("flagged").asBoolean()).isTrue();
        assertThat(findCol(findings, "f2", "ifsc_code").get("label").asText()).isEqualTo("ifsc");
        assertThat(findCol(findings, "f2", "pan_no").get("label").asText()).isEqualTo("pan");
        assertThat(findCol(findings, "f2", "payslip_ref").get("flagged").asBoolean()).isFalse();
        assertThat(findCol(findings, "f3", "hr_notes").get("label").asText()).isEqualTo("free_text");
        assertThat(findCol(findings, "f3", "benefit_plan").get("clues").toString())
            .contains("implies_sensitive_hr_attribute");

        // Link analysis discovers staff_code <-> emp_id join and HR QIs
        MvcResult linkRes = mockMvc.perform(post("/api/v1/sessions/" + sid + "/link"))
            .andExpect(status().isOk())
            .andReturn();
        String linkBody = linkRes.getResponse().getContentAsString();
        JsonNode linkJson = objectMapper.readTree(linkBody);
        assertThat(linkJson.get("join_keys").toString()).contains("staff_code");
        assertThat(linkJson.get("join_keys").toString()).contains("names_differ");
        assertThat(linkJson.get("quasi_identifier_sets").toString()).contains("designation");
        assertThat(linkJson.get("quasi_identifier_sets").toString()).contains("office_city");
        assertThat(linkJson.get("quasi_identifier_sets").toString()).contains("salary_inr");

        // Unscoped internal sharing warns about cross-department exposure
        String unscopedPurpose = """
            {
              "file_id": "f1",
              "recipient_type": "internal",
              "purpose_text": "Workforce distribution across office locations",
              "needed_fields": ["department", "designation", "office_city", "join_year", "gender"]
            }
            """;
        MvcResult unscopedRes = mockMvc.perform(put("/api/v1/sessions/" + sid + "/purpose")
                .contentType(MediaType.APPLICATION_JSON)
                .content(unscopedPurpose))
            .andExpect(status().isOk())
            .andReturn();
        assertThat(unscopedRes.getResponse().getContentAsString()).contains("CROSS_DEPARTMENT_EXPOSURE");

        // Scoped internal sharing ("Engineering" only) excludes Finance/HR/Sales/Operations completely
        String scopedPurpose = """
            {
              "file_id": "f1",
              "recipient_type": "internal",
              "purpose_text": "Engineering department staffing review",
              "needed_fields": ["department", "designation", "office_city", "join_year", "gender"],
              "scope_department": "Engineering"
            }
            """;
        MvcResult scopedRes = mockMvc.perform(put("/api/v1/sessions/" + sid + "/purpose")
                .contentType(MediaType.APPLICATION_JSON)
                .content(scopedPurpose))
            .andExpect(status().isOk())
            .andReturn();
        assertThat(scopedRes.getResponse().getContentAsString()).doesNotContain("CROSS_DEPARTMENT_EXPOSURE");

        MvcResult scopedExportRes = mockMvc.perform(post("/api/v1/sessions/" + sid + "/exports")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verdict").value("PASSED_TESTED_SCENARIOS"))
            .andExpect(jsonPath("$.after_metrics.direct_identifier_columns").value(0))
            .andExpect(jsonPath("$.after_metrics.retained_join_keys").value(0))
            .andReturn();

        JsonNode exportJson = objectMapper.readTree(scopedExportRes.getResponse().getContentAsString());
        assertThat(exportJson.get("row_count").asInt()).isEqualTo(72);
        assertThat(exportJson.get("tests_run").toString()).contains("DEPARTMENT_SCOPE");
        String eid = exportJson.get("export_id").asText();

        String exportedCsv = mockMvc.perform(get("/api/v1/sessions/" + sid + "/exports/" + eid + "/download"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(exportedCsv).contains("Engineering");
        assertThat(exportedCsv).doesNotContain("Finance");
        assertThat(exportedCsv).doesNotContain("Sales");
        assertThat(exportedCsv).doesNotContain("Operations");
        assertThat(exportedCsv).doesNotContain("EMP1001");

        // Also verify payroll compensation export generalizes salary_inr cleanly and removes UAN/PAN/IFSC/staff_code
        String payrollPurpose = """
            {
              "file_id": "f2",
              "recipient_type": "external_research",
              "purpose_text": "Salary bracket analysis by department",
              "needed_fields": ["department", "salary_inr", "bonus_inr"]
            }
            """;
        mockMvc.perform(put("/api/v1/sessions/" + sid + "/purpose")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payrollPurpose))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/sessions/" + sid + "/exports")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verdict").value("PASSED_TESTED_SCENARIOS"))
            .andExpect(jsonPath("$.after_metrics.direct_identifier_columns").value(0))
            .andExpect(jsonPath("$.after_metrics.retained_join_keys").value(0));
    }

    @Test
    @DisplayName("Bank account numbers with account header are detected and masked")
    void testBankAccountDetection() throws Exception {
        String sid = objectMapper.readTree(
            mockMvc.perform(post("/api/v1/sessions")).andReturn().getResponse().getContentAsString()
        ).get("session_id").asText();

        String csv = "emp_id,bank_account_no,department,office_city\n"
            + "EMP1001,12345678901234,Engineering,Bengaluru\n"
            + "EMP1002,22345678901234,Engineering,Bengaluru\n"
            + "EMP1003,32345678901234,Engineering,Bengaluru\n"
            + "EMP1004,42345678901234,Engineering,Bengaluru\n"
            + "EMP1005,52345678901234,Engineering,Bengaluru\n";

        mockMvc.perform(multipart("/api/v1/sessions/" + sid + "/files")
                .file(new MockMultipartFile("files", "bank.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8))))
            .andExpect(status().isCreated());

        MvcResult scanRes = mockMvc.perform(post("/api/v1/sessions/" + sid + "/scan"))
            .andExpect(status().isOk())
            .andReturn();
        assertThat(scanRes.getResponse().getContentAsString()).doesNotContain("12345678901234");
        JsonNode findings = objectMapper.readTree(scanRes.getResponse().getContentAsString()).get("findings");
        assertThat(findCol(findings, "f1", "bank_account_no").get("label").asText()).isEqualTo("bank_account");
        assertThat(findCol(findings, "f1", "bank_account_no").get("flagged").asBoolean()).isTrue();
    }

    private JsonNode findCol(JsonNode findings, String fileId, String col) {
        for (JsonNode n : findings) {
            if (fileId.equals(n.get("file_id").asText()) && col.equals(n.get("column").asText())) {
                return n;
            }
        }
        throw new AssertionError("Missing finding for " + fileId + "." + col);
    }

    private Path resolveHrSamplesDir() {
        Path p = Path.of("samples/hr");
        if (Files.exists(p)) return p;
        p = Path.of("../samples/hr");
        if (Files.exists(p)) return p;
        return Path.of("../../samples/hr");
    }
}
