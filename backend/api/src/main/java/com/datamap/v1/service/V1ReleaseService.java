package com.datamap.v1.service;

import com.datamap.engine.enums.IdentifierType;
import com.datamap.engine.masker.Masker;
import com.datamap.engine.v1.V1DetectionEngine;
import com.datamap.engine.v1.V1LinkageAndRiskEngine;
import com.datamap.engine.v1.V1MinimizerAndVerifierEngine;
import com.datamap.parser.FormulaSanitizer;
import com.datamap.v1.config.V1RuleConfig;
import com.datamap.v1.dto.V1Dtos;
import com.datamap.v1.exception.V1ApiException;
import com.datamap.v1.exception.V1ErrorCode;
import com.datamap.v1.persistence.MetadataRepository;
import com.datamap.v1.storage.SessionData;
import com.datamap.v1.storage.SessionState;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Orchestrates Purpose Lock, Minimizer transformations, CSV export,
 * post-release re-test verification, and metadata-only Release Receipt generation.
 */
@Service
public class V1ReleaseService {

    private static final SecureRandom RNG = new SecureRandom();
    private static final String RECEIPT_DISCLAIMER = "Results are tested estimates, not proof of anonymity.";

    private final V1RuleConfig ruleConfig;
    private final MetadataRepository metadataRepository;
    private final V1MinimizerAndVerifierEngine minimizerEngine = new V1MinimizerAndVerifierEngine();
    private final V1DetectionEngine detectionEngine = new V1DetectionEngine();
    private final V1LinkageAndRiskEngine linkageAndRiskEngine = new V1LinkageAndRiskEngine();

    public V1ReleaseService(V1RuleConfig ruleConfig, MetadataRepository metadataRepository) {
        this.ruleConfig = ruleConfig;
        this.metadataRepository = metadataRepository;
    }

    public V1Dtos.PurposeResponse setPurpose(SessionData session, V1Dtos.PurposeRequest req) {
        if (req == null || req.fileId() == null || req.fileId().isBlank()) {
            throw new V1ApiException(
                V1ErrorCode.REQUEST_INVALID,
                "Field 'file_id' is required.",
                Map.of("field", "file_id", "reason", "MISSING")
            );
        }
        SessionData.StoredFile file = session.getFiles().get(req.fileId());
        if (file == null) {
            throw new V1ApiException(
                V1ErrorCode.FILE_NOT_FOUND,
                "Unknown file_id: " + req.fileId(),
                Map.of("file_id", req.fileId())
            );
        }
        if (req.recipientType() == null || ruleConfig.findRecipientType(req.recipientType()).isEmpty()) {
            throw new V1ApiException(
                V1ErrorCode.PURPOSE_INVALID,
                "Unknown recipient_type.",
                Map.of("field", "recipient_type", "reason", "UNKNOWN_RECIPIENT_TYPE")
            );
        }
        String trimmedPurpose = req.purposeText() == null ? "" : req.purposeText().trim();
        if (trimmedPurpose.isEmpty() || trimmedPurpose.length() > ruleConfig.getLimits().maxPurposeChars()) {
            throw new V1ApiException(
                V1ErrorCode.REQUEST_INVALID,
                "purpose_text must be 1 to " + ruleConfig.getLimits().maxPurposeChars() + " characters.",
                Map.of("field", "purpose_text", "reason", "INVALID_LENGTH")
            );
        }
        if (minimizerEngine.containsPersonalDataInPurpose(trimmedPurpose)) {
            throw new V1ApiException(
                V1ErrorCode.PURPOSE_INVALID,
                "purpose_text must not contain personal identifiers (phone, email, Aadhaar, PAN).",
                Map.of("field", "purpose_text", "reason", "PERSONAL_DATA_IN_PURPOSE")
            );
        }
        if (req.neededFields() == null || req.neededFields().isEmpty() || req.neededFields().size() > 100) {
            throw new V1ApiException(
                V1ErrorCode.PURPOSE_INVALID,
                "needed_fields must contain 1 to 100 column names.",
                Map.of("field", "needed_fields", "reason", "EMPTY_NEEDED_FIELDS")
            );
        }
        Set<String> existingCols = new HashSet<>(file.getHeaders());
        for (String nf : req.neededFields()) {
            if (nf == null || !existingCols.contains(nf)) {
                throw new V1ApiException(
                    V1ErrorCode.PURPOSE_INVALID,
                    "Unknown column in needed_fields: " + nf,
                    Map.of("field", "needed_fields", "reason", "UNKNOWN_FIELD")
                );
            }
        }

        String presetId = (req.thresholdPreset() != null && !req.thresholdPreset().isBlank())
            ? req.thresholdPreset()
            : ruleConfig.findRecipientType(req.recipientType()).orElseThrow().preset();

        V1RuleConfig.Preset preset = ruleConfig.findPreset(presetId)
            .orElseThrow(() -> new V1ApiException(
                V1ErrorCode.PURPOSE_INVALID,
                "Unknown threshold_preset: " + presetId,
                Map.of("field", "threshold_preset", "reason", "UNKNOWN_PRESET")
            ));

        List<V1DetectionEngine.Finding> fileFindings = extractFileFindings(session.getScanResult(), file.getFileId());
        Set<String> joinKeyCols = extractJoinKeyCols(session.getLinkResult(), file.getFileId());
        List<String> qiCols = extractQiCols(session.getLinkResult(), file.getFileId());

        V1LinkageAndRiskEngine.TableSpec tableSpec = new V1LinkageAndRiskEngine.TableSpec(
            file.getFileId(), file.getHeaders(), file.getRows(), file.getRowRefs()
        );
        String trimmedScopeDept = (req.scopeDepartment() == null || req.scopeDepartment().isBlank())
            ? null
            : req.scopeDepartment().trim();
        if (trimmedScopeDept != null) {
            if (minimizerEngine.containsPersonalDataInPurpose(trimmedScopeDept)) {
                throw new V1ApiException(
                    V1ErrorCode.PURPOSE_INVALID,
                    "scope_department must not contain personal identifiers.",
                    Map.of("field", "scope_department", "reason", "PERSONAL_DATA_IN_PURPOSE")
                );
            }
            tableSpec = applyDepartmentScope(tableSpec, trimmedScopeDept);
        }

        V1MinimizerAndVerifierEngine.PurposeProposal proposal = minimizerEngine.propose(
            tableSpec, fileFindings, joinKeyCols, qiCols, req.neededFields(), preset.k()
        );

        List<V1Dtos.IssueItem> issueItems = new ArrayList<>(
            proposal.issues().stream()
                .map(i -> new V1Dtos.IssueItem(i.check(), i.severity(), i.column(), i.detail()))
                .toList()
        );
        if ("internal".equals(req.recipientType()) && trimmedScopeDept == null) {
            String deptCol = findDepartmentColumn(file.getHeaders());
            if (deptCol != null) {
                int distinctDepts = countDistinctColumnValues(file.getHeaders(), file.getRows(), deptCol);
                if (distinctDepts > 1) {
                    issueItems.add(new V1Dtos.IssueItem(
                        "CROSS_DEPARTMENT_EXPOSURE",
                        "warning",
                        deptCol,
                        "Dataset spans " + distinctDepts + " departments; unscoped internal exports allow staff from one department to view records from other departments unless scoped."
                    ));
                }
            }
        }

        V1Dtos.PurposeResponse response = new V1Dtos.PurposeResponse(
            SessionState.PURPOSE_SET.name(),
            file.getFileId(),
            preset.id(),
            preset.k(),
            proposal.verdict(),
            List.copyOf(issueItems),
            proposal.proposedTransforms().stream()
                .map(t -> new V1Dtos.TransformPlanItem(t.column(), t.op(), t.params() == null ? Map.of() : t.params(), t.reason()))
                .toList(),
            toMetricsDto(proposal.beforeMetrics())
        );

        session.setPurposeRequest(new V1Dtos.PurposeRequest(
            file.getFileId(),
            req.recipientType(),
            trimmedPurpose,
            List.copyOf(new LinkedHashSet<>(req.neededFields())),
            preset.id(),
            trimmedScopeDept
        ));
        session.setPurposeResponse(response);
        session.setState(SessionState.PURPOSE_SET);
        return response;
    }

    public V1Dtos.ExportResultResponse exportAndVerify(SessionData session, V1Dtos.ExportRequest req) {
        String format = (req == null || req.format() == null || req.format().isBlank()) ? "csv" : req.format();
        if (!"csv".equals(format)) {
            throw new V1ApiException(
                V1ErrorCode.REQUEST_INVALID,
                "Only 'csv' export format is supported in v1.",
                Map.of("field", "format", "reason", "UNSUPPORTED_FORMAT")
            );
        }

        V1Dtos.PurposeResponse purpose = session.getPurposeResponse();
        V1Dtos.PurposeRequest purposeReq = session.getPurposeRequest();
        SessionData.StoredFile sourceFile = session.getFiles().get(purpose.fileId());

        List<V1Dtos.TransformPlanItem> requestedPlan = (req != null && req.transforms() != null)
            ? req.transforms()
            : purpose.proposedTransforms();

        List<V1MinimizerAndVerifierEngine.TransformOp> enginePlan = requestedPlan.stream()
            .map(t -> new V1MinimizerAndVerifierEngine.TransformOp(
                t.column(),
                t.op(),
                t.params() == null ? Map.of() : t.params(),
                t.reason() == null ? "user_plan" : t.reason()
            ))
            .toList();

        List<V1DetectionEngine.Finding> fileFindings = extractFileFindings(session.getScanResult(), sourceFile.getFileId());
        Set<String> blockingIds = new HashSet<>();
        Set<String> outlierPiiCols = new HashSet<>();
        for (V1DetectionEngine.Finding f : fileFindings) {
            if (V1MinimizerAndVerifierEngine.isBlockingIdentifier(f)) {
                blockingIds.add(f.column().toLowerCase(Locale.ROOT));
            }
            if ("outlier_pii".equals(f.label())) {
                outlierPiiCols.add(f.column().toLowerCase(Locale.ROOT));
            }
        }
        Set<String> joinKeyCols = extractJoinKeyCols(session.getLinkResult(), sourceFile.getFileId());

        V1LinkageAndRiskEngine.TableSpec sourceSpec = new V1LinkageAndRiskEngine.TableSpec(
            sourceFile.getFileId(), sourceFile.getHeaders(), sourceFile.getRows(), sourceFile.getRowRefs()
        );
        String scopeDept = purposeReq != null ? purposeReq.scopeDepartment() : null;
        if (scopeDept != null && !scopeDept.isBlank()) {
            sourceSpec = applyDepartmentScope(sourceSpec, scopeDept);
        }

        V1MinimizerAndVerifierEngine.TransformedTable transformed;
        try {
            transformed = minimizerEngine.applyPlan(
                sourceSpec, enginePlan, blockingIds, joinKeyCols, outlierPiiCols, false
            );
        } catch (V1MinimizerAndVerifierEngine.PlanValidationException ex) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("column", ex.getColumn());
            details.put("reason", ex.getReason());
            throw new V1ApiException(V1ErrorCode.PLAN_INVALID, ex.getMessage(), details);
        }

        byte[] csvBytes = writeCsvBytes(transformed.headers(), transformed.rows(), transformed.numericFlags());
        String exportSha256 = computeSha256(csvBytes);
        boolean sourceUnchanged = computeSha256(sourceFile.getRawBytes()).equals(sourceFile.getSha256());

        // Re-parse the exact exported CSV bytes (true post-release verification)
        ParsedCsv reparsed = reparseCsvBytes(csvBytes);

        String exportFileId = sourceFile.getFileId() + "_export";
        V1DetectionEngine.ScanOutput afterScan = detectionEngine.scanAll(
            List.of(new V1DetectionEngine.TableInput(exportFileId, reparsed.headers(), reparsed.rows()))
        );

        // Re-run linkage against all OTHER original files in the session
        List<V1LinkageAndRiskEngine.TableSpec> linkageTables = new ArrayList<>();
        linkageTables.add(new V1LinkageAndRiskEngine.TableSpec(
            exportFileId, reparsed.headers(), reparsed.rows(), transformed.rowRefs()
        ));
        for (SessionData.StoredFile other : session.getFiles().values()) {
            if (!other.getFileId().equals(sourceFile.getFileId())) {
                linkageTables.add(new V1LinkageAndRiskEngine.TableSpec(
                    other.getFileId(), other.getHeaders(), other.getRows(), other.getRowRefs()
                ));
            }
        }

        List<V1LinkageAndRiskEngine.JoinKey> afterJoinKeys = linkageAndRiskEngine.discoverJoinKeys(linkageTables, null);
        Set<String> afterExportJoinCols = new HashSet<>();
        for (V1LinkageAndRiskEngine.JoinKey jk : afterJoinKeys) {
            if (jk.fileA().equals(exportFileId)) {
                afterExportJoinCols.add(jk.colA().toLowerCase(Locale.ROOT));
            } else if (jk.fileB().equals(exportFileId)) {
                afterExportJoinCols.add(jk.colB().toLowerCase(Locale.ROOT));
            }
        }

        List<String> fixedRefs = purpose.beforeMetrics().replayPools().stream()
            .map(V1Dtos.ReplayPoolEntry::rowRef)
            .toList();

        V1MinimizerAndVerifierEngine.Metrics afterMetricsEngine = minimizerEngine.computeMetrics(
            new V1LinkageAndRiskEngine.TableSpec(exportFileId, reparsed.headers(), reparsed.rows(), transformed.rowRefs()),
            afterScan.findings(),
            afterExportJoinCols,
            purpose.beforeMetrics().declaredSet(),
            fixedRefs
        );
        V1Dtos.MetricsSnapshot afterMetrics = toMetricsDto(afterMetricsEngine);

        int kThreshold = purpose.kThreshold();
        List<V1Dtos.IssueItem> failingChecks = new ArrayList<>();
        if (afterMetrics.directIdentifierColumns() > 0) {
            failingChecks.add(new V1Dtos.IssueItem(
                "DIRECT_IDENTIFIER_PRESENT", "blocking", null,
                afterMetrics.directIdentifierColumns() + " direct-identifier column(s) remain in export."
            ));
        }
        if (afterMetrics.retainedJoinKeys() > 0) {
            failingChecks.add(new V1Dtos.IssueItem(
                "JOIN_PATH_REMAINS", "blocking", null,
                afterMetrics.retainedJoinKeys() + " join key(s) still link to other session files."
            ));
        }
        if (afterMetrics.rowsUniqueOnDeclaredSet() > 0) {
            failingChecks.add(new V1Dtos.IssueItem(
                "UNIQUE_ROWS_ON_DECLARED_SET", "blocking", null,
                afterMetrics.rowsUniqueOnDeclaredSet() + " unique rows remain on declared set."
            ));
        }
        if (afterMetrics.k() < kThreshold) {
            failingChecks.add(new V1Dtos.IssueItem(
                "K_BELOW_THRESHOLD", "blocking", null,
                "Smallest group k=" + afterMetrics.k() + " is below target k=" + kThreshold + "."
            ));
        }
        boolean replayPoolBelow = afterMetrics.replayPools().stream()
            .anyMatch(p -> p.poolSize() == null || p.poolSize() < kThreshold);
        if (replayPoolBelow) {
            failingChecks.add(new V1Dtos.IssueItem(
                "REPLAY_POOL_BELOW_THRESHOLD", "blocking", null,
                "At least one riskiest row still has a pool smaller than k=" + kThreshold + "."
            ));
        }

        String verdict = failingChecks.isEmpty() ? "PASSED_TESTED_SCENARIOS" : "NEEDS_CHANGES";

        int minReplayPool = afterMetrics.replayPools().stream()
            .filter(p -> p.poolSize() != null)
            .mapToInt(V1Dtos.ReplayPoolEntry::poolSize)
            .min()
            .orElse(0);

        List<V1Dtos.TestRunItem> testsRunList = new ArrayList<>(List.of(
            new V1Dtos.TestRunItem(
                "DETECTION_RERUN",
                "Direct-identifier detection on the export",
                afterMetrics.directIdentifierColumns() == 0 ? "PASS" : "FAIL",
                afterMetrics.directIdentifierColumns() + " direct-identifier columns"
            ),
            new V1Dtos.TestRunItem(
                "JOIN_KEY_RESCAN",
                "Join-key scan against the original other files",
                afterMetrics.retainedJoinKeys() == 0 ? "PASS" : "FAIL",
                afterMetrics.retainedJoinKeys() + " join keys"
            ),
            new V1Dtos.TestRunItem(
                "UNIQUENESS_K",
                "Uniqueness and k on the declared set",
                (afterMetrics.rowsUniqueOnDeclaredSet() == 0 && afterMetrics.k() >= kThreshold) ? "PASS" : "FAIL",
                afterMetrics.rowsUniqueOnDeclaredSet() + " unique rows, k = " + afterMetrics.k()
            ),
            new V1Dtos.TestRunItem(
                "REPLAY_RISKIEST_ROWS",
                "Replay on the three riskiest original rows",
                !replayPoolBelow ? "PASS" : "FAIL",
                "smallest pool = " + minReplayPool
            )
        ));
        if (scopeDept != null && !scopeDept.isBlank()) {
            testsRunList.add(new V1Dtos.TestRunItem(
                "DEPARTMENT_SCOPE",
                "Department isolation scoping",
                "PASS",
                "Scoped export to 1 department (" + reparsed.rows().size() + " rows); other departments excluded"
            ));
        }
        List<V1Dtos.TestRunItem> testsRun = List.copyOf(testsRunList);

        List<V1Dtos.TestNotRunItem> testsNotRun = List.of(
            new V1Dtos.TestNotRunItem("FREE_TEXT_NAMES", "Names inside free text", "No name detector in this version."),
            new V1Dtos.TestNotRunItem("OUTSIDE_DATASETS", "Linking with outside datasets", "No external data was provided."),
            new V1Dtos.TestNotRunItem("MULTI_RELEASE_DIFFERENCES", "Differences between several releases", "Each release is tested alone.")
        );

        String exportId = generateExportId();
        String nowIso = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        String baseName = sourceFile.getName().replaceAll("(?i)\\.(csv|xlsx)$", "");
        String exportFilename = baseName + "_protected.csv";

        String baseUrl = "/api/v1/sessions/" + session.getSessionId() + "/exports/" + exportId;
        V1Dtos.ExportResultResponse exportResult = new V1Dtos.ExportResultResponse(
            exportId,
            nowIso,
            sourceFile.getFileId(),
            exportFilename,
            "csv",
            csvBytes.length,
            reparsed.rows().size(),
            exportSha256,
            verdict,
            failingChecks,
            purpose.beforeMetrics(),
            afterMetrics,
            testsRun,
            testsNotRun,
            new V1Dtos.ExportLinks(baseUrl + "/download", baseUrl + "/receipt", baseUrl + "/receipt?format=html")
        );

        // Build fields_kept & fields_removed for Release Receipt
        List<V1Dtos.KeptFieldInfo> fieldsKept = new ArrayList<>();
        List<V1Dtos.RemovedFieldInfo> fieldsRemoved = new ArrayList<>();
        Set<String> keptCols = new HashSet<>(transformed.headers());
        Map<String, V1MinimizerAndVerifierEngine.TransformOp> appliedByCol = new LinkedHashMap<>();
        for (V1MinimizerAndVerifierEngine.TransformOp op : transformed.appliedPlan()) {
            appliedByCol.put(op.column(), op);
        }

        for (String h : sourceFile.getHeaders()) {
            if (keptCols.contains(h)) {
                V1MinimizerAndVerifierEngine.TransformOp op = appliedByCol.get(h);
                fieldsKept.add(new V1Dtos.KeptFieldInfo(h, op.op(), op.params()));
            } else {
                String reason = enginePlan.stream()
                    .filter(p -> h.equals(p.column()))
                    .findFirst()
                    .map(V1MinimizerAndVerifierEngine.TransformOp::reason)
                    .orElse("dropped");
                fieldsRemoved.add(new V1Dtos.RemovedFieldInfo(h, reason));
            }
        }

        V1Dtos.ReleaseReceiptResponse receipt = new V1Dtos.ReleaseReceiptResponse(
            exportId,
            nowIso,
            ruleConfig.getRulesetVersion(),
            new V1Dtos.ReceiptExportInfo(exportFilename, "csv", reparsed.rows().size(), exportSha256),
            new V1Dtos.ReceiptSourceInfo(sourceFile.getFileId(), sourceFile.getName(), sourceFile.getSha256(), sourceUnchanged),
            new V1Dtos.ReceiptContextInfo(purposeReq.recipientType(), purposeReq.purposeText(), purpose.preset(), kThreshold),
            fieldsKept,
            fieldsRemoved,
            purpose.beforeMetrics(),
            afterMetrics,
            testsRun,
            testsNotRun,
            verdict,
            failingChecks,
            RECEIPT_DISCLAIMER
        );

        String receiptHtml = renderReceiptHtml(receipt);
        session.getExports().put(
            exportId,
            new SessionData.StoredExport(exportResult, receipt, receiptHtml, csvBytes, reparsed.headers(), reparsed.rows())
        );
        session.setState(SessionState.APPLIED);

        metadataRepository.saveReceipt(session.getSessionId(), receipt, receiptHtml);
        return exportResult;
    }

    public V1Dtos.PreviewResponse previewUploadedFile(SessionData session, SessionData.StoredFile file, int limit) {
        List<String> qiCols = extractQiCols(session.getLinkResult(), file.getFileId());
        Set<String> qiSet = new HashSet<>(qiCols);
        boolean showPlainQi = ruleConfig.isShowQuasiIdentifierValues();

        List<V1Dtos.PreviewColumnMeta> colsMeta = new ArrayList<>(file.getHeaders().size());
        for (String h : file.getHeaders()) {
            String disp = (showPlainQi && qiSet.contains(h)) ? "plain" : "masked";
            colsMeta.add(new V1Dtos.PreviewColumnMeta(h, disp));
        }

        int maxRows = Math.min(limit, file.getRows().size());
        List<V1Dtos.PreviewRow> previewRows = new ArrayList<>(maxRows);
        for (int r = 0; r < maxRows; r++) {
            List<String> rawRow = file.getRows().get(r);
            List<String> outCells = new ArrayList<>(file.getHeaders().size());
            for (int c = 0; c < file.getHeaders().size(); c++) {
                String raw = c < rawRow.size() ? rawRow.get(c) : null;
                if (raw == null || raw.isEmpty()) {
                    outCells.add(null);
                } else if ("plain".equals(colsMeta.get(c).display())) {
                    outCells.add(raw);
                } else {
                    outCells.add(Masker.maskGeneric(raw));
                }
            }
            previewRows.add(new V1Dtos.PreviewRow(file.getRowRefs().get(r), outCells));
        }
        return new V1Dtos.PreviewResponse(file.getFileId(), colsMeta, previewRows);
    }

    public V1Dtos.PreviewResponse previewExport(SessionData.StoredExport export, int limit) {
        List<V1Dtos.PreviewColumnMeta> colsMeta = export.getHeaders().stream()
            .map(h -> new V1Dtos.PreviewColumnMeta(h, "plain"))
            .toList();
        int maxRows = Math.min(limit, export.getRows().size());
        List<V1Dtos.PreviewRow> previewRows = new ArrayList<>(maxRows);
        for (int r = 0; r < maxRows; r++) {
            List<String> cells = new ArrayList<>(export.getHeaders().size());
            List<String> row = export.getRows().get(r);
            for (int c = 0; c < export.getHeaders().size(); c++) {
                String val = c < row.size() ? row.get(c) : "";
                cells.add(val.isEmpty() ? null : val);
            }
            previewRows.add(new V1Dtos.PreviewRow("r_" + r, cells));
        }
        return new V1Dtos.PreviewResponse(export.getResult().exportId(), colsMeta, previewRows);
    }

    private byte[] writeCsvBytes(List<String> headers, List<List<String>> rows, List<Boolean> numericFlags) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             OutputStreamWriter writer = new OutputStreamWriter(baos, StandardCharsets.UTF_8);
             CSVPrinter printer = new CSVPrinter(writer, CSVFormat.RFC4180)) {

            List<String> safeHeaders = new ArrayList<>(headers.size());
            for (String h : headers) {
                safeHeaders.add(FormulaSanitizer.sanitizeCell(h));
            }
            printer.printRecord(safeHeaders);

            for (List<String> row : rows) {
                List<String> out = new ArrayList<>(headers.size());
                for (int i = 0; i < headers.size(); i++) {
                    String val = i < row.size() ? row.get(i) : "";
                    boolean isNumeric = i < numericFlags.size() && numericFlags.get(i);
                    out.add(isNumeric ? val : FormulaSanitizer.sanitizeCell(val));
                }
                printer.printRecord(out);
            }
            printer.flush();
            return baos.toByteArray();
        } catch (Exception e) {
            throw new V1ApiException(V1ErrorCode.INTERNAL, "Failed to write protected CSV.");
        }
    }

    private ParsedCsv reparseCsvBytes(byte[] csvBytes) {
        try (CSVParser parser = CSVFormat.RFC4180.builder()
                .setHeader()
                .setSkipHeaderRecord(true)
                .build()
                .parse(new InputStreamReader(new ByteArrayInputStream(csvBytes), StandardCharsets.UTF_8))) {
            List<String> headers = parser.getHeaderNames();
            List<List<String>> rows = new ArrayList<>();
            for (CSVRecord rec : parser) {
                List<String> row = new ArrayList<>(headers.size());
                for (int i = 0; i < headers.size(); i++) {
                    row.add(i < rec.size() ? rec.get(i) : "");
                }
                rows.add(row);
            }
            return new ParsedCsv(headers, rows);
        } catch (Exception e) {
            throw new V1ApiException(V1ErrorCode.INTERNAL, "Failed to re-parse exported CSV for verification.");
        }
    }

    private String renderReceiptHtml(V1Dtos.ReleaseReceiptResponse r) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">")
            .append("<title>DataMap Release Receipt - ").append(esc(r.releaseId())).append("</title>")
            .append("<style>body{font-family:system-ui,sans-serif;max-width:860px;margin:24px auto;padding:0 16px;color:#0f172a}")
            .append("h1{color:#003579;margin-bottom:4px}table{width:100%;border-collapse:collapse;margin:12px 0}")
            .append("th,td{border:1px solid #cbd5e1;padding:6px 10px;text-align:left;font-size:14px}th{background:#f1f5f9}")
            .append(".badge{display:inline-block;padding:4px 10px;border-radius:12px;font-weight:700;background:#e0f2fe;color:#0369a1}")
            .append(".warn{background:#fff7ed;border:1px solid #fdba74;padding:10px;border-radius:6px;margin-top:12px}</style></head><body>")
            .append("<h1>DataMap Release Receipt</h1>")
            .append("<p><strong>Release ID:</strong> ").append(esc(r.releaseId()))
            .append(" &nbsp;|&nbsp; <strong>Created:</strong> ").append(esc(r.createdAt()))
            .append(" &nbsp;|&nbsp; <strong>Verdict:</strong> <span class=\"badge\">").append(esc(r.verdict())).append("</span></p>")
            .append("<h3>Source &amp; Export Integrity</h3><ul>")
            .append("<li><strong>Source:</strong> ").append(esc(r.source().name())).append(" (SHA-256: <code>").append(esc(r.source().sha256())).append("</code>, unchanged: ").append(r.source().unchangedAfterExport()).append(")</li>")
            .append("<li><strong>Export:</strong> ").append(esc(r.export().filename())).append(" (").append(r.export().rowCount()).append(" rows, SHA-256: <code>").append(esc(r.export().sha256())).append("</code>)</li>")
            .append("<li><strong>Recipient / Purpose:</strong> ").append(esc(r.context().recipientType())).append(" — ").append(esc(r.context().purposeText())).append(" (k target: ").append(r.context().kThreshold()).append(")</li>")
            .append("</ul><h3>Before vs After</h3><table><tr><th>Metric</th><th>Before</th><th>After</th></tr>")
            .append("<tr><td>Direct identifier columns</td><td>").append(r.before().directIdentifierColumns()).append("</td><td>").append(r.after().directIdentifierColumns()).append("</td></tr>")
            .append("<tr><td>Retained join keys</td><td>").append(r.before().retainedJoinKeys()).append("</td><td>").append(r.after().retainedJoinKeys()).append("</td></tr>")
            .append("<tr><td>Unique rows on declared set</td><td>").append(r.before().rowsUniqueOnDeclaredSet()).append("</td><td>").append(r.after().rowsUniqueOnDeclaredSet()).append("</td></tr>")
            .append("<tr><td>Minimum k</td><td>").append(r.before().k()).append("</td><td>").append(r.after().k()).append("</td></tr></table>")
            .append("<h3>Tests Performed</h3><ul>");
        for (V1Dtos.TestRunItem t : r.testsRun()) {
            sb.append("<li><strong>").append(esc(t.name())).append(":</strong> ").append(esc(t.result())).append(" (").append(esc(t.detail())).append(")</li>");
        }
        sb.append("</ul><h3>Tests Not Performed</h3><ul>");
        for (V1Dtos.TestNotRunItem t : r.testsNotRun()) {
            sb.append("<li><strong>").append(esc(t.name())).append(":</strong> ").append(esc(t.reason())).append("</li>");
        }
        sb.append("</ul><div class=\"warn\">").append(esc(r.disclaimer())).append("</div></body></html>");
        return sb.toString();
    }

    private String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private List<V1DetectionEngine.Finding> extractFileFindings(V1Dtos.ScanResultResponse scan, String fileId) {
        if (scan == null) return List.of();
        return scan.findings().stream()
            .filter(f -> fileId.equals(f.fileId()))
            .map(f -> new V1DetectionEngine.Finding(
                f.fileId(), f.column(), f.ordinal(), f.flagged(), f.label(), f.confidence(),
                f.reasons(), f.explanation(),
                f.clues().stream().map(c -> new V1DetectionEngine.Clue(c.type(), c.reveals(), c.detail())).toList(),
                f.hitCounts(), f.maskedSample()
            ))
            .toList();
    }

    private Set<String> extractJoinKeyCols(V1Dtos.LinkResultResponse link, String fileId) {
        Set<String> cols = new HashSet<>();
        if (link == null) return cols;
        for (V1Dtos.JoinKeyItem jk : link.joinKeys()) {
            if (fileId.equals(jk.fileA())) cols.add(jk.colA().toLowerCase(Locale.ROOT));
            if (fileId.equals(jk.fileB())) cols.add(jk.colB().toLowerCase(Locale.ROOT));
        }
        return cols;
    }

    private List<String> extractQiCols(V1Dtos.LinkResultResponse link, String fileId) {
        if (link == null) return List.of();
        return link.quasiIdentifierSets().stream()
            .filter(q -> fileId.equals(q.fileId()))
            .findFirst()
            .map(V1Dtos.QuasiIdentifierSet::columns)
            .orElse(List.of());
    }

    private V1Dtos.MetricsSnapshot toMetricsDto(V1MinimizerAndVerifierEngine.Metrics m) {
        return new V1Dtos.MetricsSnapshot(
            m.rowCount(),
            m.directIdentifierColumns(),
            m.retainedJoinKeys(),
            m.declaredSet(),
            m.rowsUniqueOnDeclaredSet(),
            m.k(),
            m.replayPools().stream().map(p -> new V1Dtos.ReplayPoolEntry(p.rowRef(), p.poolSize())).toList()
        );
    }

    private V1LinkageAndRiskEngine.TableSpec applyDepartmentScope(
        V1LinkageAndRiskEngine.TableSpec source,
        String scopeDepartment
    ) {
        String deptCol = findDepartmentColumn(source.headers());
        if (deptCol == null) {
            throw new V1ApiException(
                V1ErrorCode.PURPOSE_INVALID,
                "Selected file does not have a department column for department scoping.",
                Map.of("field", "scope_department", "reason", "SCOPE_COLUMN_MISSING")
            );
        }
        int deptIdx = source.headers().indexOf(deptCol);
        List<List<String>> filteredRows = new ArrayList<>();
        List<String> filteredRefs = new ArrayList<>();
        for (int i = 0; i < source.rows().size(); i++) {
            List<String> row = source.rows().get(i);
            String cell = (deptIdx < row.size() && row.get(deptIdx) != null) ? row.get(deptIdx).trim() : "";
            if (cell.equalsIgnoreCase(scopeDepartment)) {
                filteredRows.add(row);
                filteredRefs.add(source.rowRefs().get(i));
            }
        }
        if (filteredRows.isEmpty()) {
            throw new V1ApiException(
                V1ErrorCode.PURPOSE_INVALID,
                "No rows match the selected department scope.",
                Map.of("field", "scope_department", "reason", "EMPTY_DEPARTMENT_SCOPE")
            );
        }
        return new V1LinkageAndRiskEngine.TableSpec(
            source.fileId(),
            source.headers(),
            filteredRows,
            filteredRefs
        );
    }

    private String findDepartmentColumn(List<String> headers) {
        for (String h : headers) {
            if (h != null) {
                String norm = h.trim().toLowerCase(Locale.ROOT);
                if ("department".equals(norm) || "dept".equals(norm)) {
                    return h;
                }
            }
        }
        return null;
    }

    private int countDistinctColumnValues(List<String> headers, List<List<String>> rows, String colName) {
        int idx = headers.indexOf(colName);
        if (idx < 0) return 0;
        Set<String> distinct = new HashSet<>();
        for (List<String> row : rows) {
            if (idx < row.size() && row.get(idx) != null) {
                String v = row.get(idx).trim();
                if (!v.isEmpty()) {
                    distinct.add(v.toLowerCase(Locale.ROOT));
                }
            }
        }
        return distinct.size();
    }

    private String generateExportId() {
        byte[] b = new byte[9];
        RNG.nextBytes(b);
        return "x_" + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private String computeSha256(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private record ParsedCsv(List<String> headers, List<List<String>> rows) {}
}
