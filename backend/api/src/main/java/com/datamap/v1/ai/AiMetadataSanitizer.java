package com.datamap.v1.ai;

import com.datamap.engine.v1.V1ReplayEngine;
import com.datamap.v1.config.V1RuleConfig;
import com.datamap.v1.dto.V1Dtos;
import com.datamap.v1.exception.V1ApiException;
import com.datamap.v1.exception.V1ErrorCode;
import com.datamap.v1.storage.SessionData;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strict allowlisted metadata preparation and sanitization layer.
 * Never includes raw spreadsheet rows, cell values, raw filenames, raw sample values,
 * small-group values, row-level replay labels, raw purpose text, or session IDs.
 */
@Component
public class AiMetadataSanitizer {

    private static final int MAX_LABEL_LENGTH = 64;

    private static final Pattern EMAIL_PATTERN = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)(?:\\+?91[\\s-]?)?[6-9]\\d{9}(?!\\d)");
    private static final Pattern PAN_PATTERN = Pattern.compile("\\b[A-Za-z]{5}\\d{4}[A-Za-z]\\b");
    private static final Pattern AADHAAR_PATTERN = Pattern.compile("(?<!\\d)\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}(?!\\d)");
    private static final Pattern USN_PATTERN = Pattern.compile("\\b1[A-Za-z]{2}\\d{2}[A-Za-z]{2}\\d{3}\\b");
    private static final Pattern DATE_PATTERN = Pattern.compile(
        "^(?:\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}|\\d{1,2}[-/]\\d{1,2}[-/]\\d{2,4})$"
    );
    private static final Pattern NUMERIC_PATTERN = Pattern.compile("^-?\\d+(?:\\.\\d+)?$");

    private final ObjectMapper objectMapper;
    private final GeminiProperties properties;

    public AiMetadataSanitizer(ObjectMapper objectMapper, GeminiProperties properties) {
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public record ColumnRefMeta(
        String fileId,
        String columnRef,
        String originalColumnName,
        String sanitizedLabel,
        String deterministicStatus,
        boolean blockingIdentifierOrJoinKey
    ) {}

    public record SanitizedSnapshot(
        String scope,
        String fingerprint,
        String payloadJson,
        Map<String, ColumnRefMeta> columnRefs
    ) {}

    public SanitizedSnapshot buildScanSnapshot(SessionData session, String filterFileId) {
        V1Dtos.ScanResultResponse scan = session.getScanResult();
        Map<String, ColumnRefMeta> refMap = new LinkedHashMap<>();
        List<Map<String, Object>> filesMeta = new ArrayList<>();

        for (SessionData.StoredFile file : session.getFiles().values()) {
            if (filterFileId != null && !filterFileId.isBlank() && !file.getFileId().equals(filterFileId)) {
                continue;
            }
            List<Map<String, Object>> colsMeta = new ArrayList<>();
            List<String> headers = file.getHeaders();
            for (int i = 0; i < headers.size(); i++) {
                String colName = headers.get(i);
                int ordinal = i + 1;
                String colRef = file.getFileId() + ":c_" + ordinal;
                String sanitized = sanitizeLabel(colName);
                V1Dtos.ScanFindingItem finding = findScanFinding(scan, file.getFileId(), colName);
                String detStatus = toDeterministicStatus(finding);
                boolean blocking = isBlockingScanFinding(finding);

                refMap.put(colRef, new ColumnRefMeta(
                    file.getFileId(), colRef, colName, sanitized, detStatus, blocking
                ));

                ColumnStats stats = computeCoarseColumnStats(file.getRows(), i);
                Map<String, Object> colEntry = new LinkedHashMap<>();
                colEntry.put("column_ref", colRef);
                colEntry.put("sanitized_label", sanitized);
                colEntry.put("coarse_data_type", stats.coarseType());
                colEntry.put("null_ratio_bucket", stats.nullBucket());
                colEntry.put("uniqueness_ratio_bucket", stats.uniquenessBucket());
                if (finding != null) {
                    colEntry.put("deterministic_flagged", finding.flagged());
                    colEntry.put("deterministic_label", finding.label());
                    colEntry.put("deterministic_confidence", finding.confidence());
                    colEntry.put("evidence_codes", sanitizeStringList(finding.reasons(), 8, 64));
                    if (finding.clues() != null && !finding.clues().isEmpty()) {
                        List<Map<String, Object>> clueTypes = new ArrayList<>();
                        for (V1Dtos.ClueItem clue : finding.clues()) {
                            clueTypes.add(Map.of(
                                "type", sanitizeCode(clue.type()),
                                "reveals", sanitizeStringList(clue.reveals(), 6, 32)
                            ));
                        }
                        colEntry.put("clue_categories", clueTypes);
                    }
                    if (finding.hitCounts() != null && !finding.hitCounts().isEmpty()) {
                        Map<String, String> hitBuckets = new LinkedHashMap<>();
                        for (Map.Entry<String, Integer> e : finding.hitCounts().entrySet()) {
                            hitBuckets.put(sanitizeCode(e.getKey()), bucketCount(e.getValue()));
                        }
                        colEntry.put("hit_count_buckets", hitBuckets);
                    }
                }
                colsMeta.add(colEntry);
            }

            Map<String, Object> fileEntry = new LinkedHashMap<>();
            fileEntry.put("file_ref", file.getFileId());
            fileEntry.put("file_type", file.getType());
            fileEntry.put("row_count_bucket", bucketRowCount(file.getRows().size()));
            fileEntry.put("column_count", headers.size());
            fileEntry.put("columns", colsMeta);
            filesMeta.add(fileEntry);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("analysis_scope", "SCAN");
        payload.put("summary", Map.of(
            "file_count", filesMeta.size(),
            "columns_scanned", scan.summary().columnsScanned(),
            "identifier_columns", scan.summary().identifierColumns(),
            "low_confidence_columns", scan.summary().lowConfidenceColumns(),
            "hidden_clues", scan.summary().hiddenClues()
        ));
        payload.put("files", filesMeta);

        String json = serializeAndGuard(payload);
        String fingerprint = "SCAN|" + (filterFileId == null ? "all" : filterFileId) + "|" + scan.scannedAt();
        return new SanitizedSnapshot("SCAN", fingerprint, json, refMap);
    }

    public SanitizedSnapshot buildLinkRiskSnapshot(
        SessionData session,
        V1ReplayEngine.ReplayOutput replayOutput
    ) {
        V1Dtos.LinkResultResponse link = session.getLinkResult();
        Map<String, ColumnRefMeta> refMap = new LinkedHashMap<>();
        Map<String, String> nameToRefByFile = new LinkedHashMap<>();

        for (SessionData.StoredFile file : session.getFiles().values()) {
            List<String> headers = file.getHeaders();
            for (int i = 0; i < headers.size(); i++) {
                String colName = headers.get(i);
                String colRef = file.getFileId() + ":c_" + (i + 1);
                String sanitized = sanitizeLabel(colName);
                V1Dtos.ScanFindingItem finding = findScanFinding(session.getScanResult(), file.getFileId(), colName);
                refMap.put(colRef, new ColumnRefMeta(
                    file.getFileId(), colRef, colName, sanitized, toDeterministicStatus(finding), isBlockingScanFinding(finding)
                ));
                nameToRefByFile.put(file.getFileId() + "::" + colName.toLowerCase(Locale.ROOT), colRef);
            }
        }

        List<Map<String, Object>> joinKeysMeta = new ArrayList<>();
        for (V1Dtos.JoinKeyItem jk : link.joinKeys()) {
            Map<String, Object> j = new LinkedHashMap<>();
            j.put("file_a_ref", jk.fileA());
            j.put("col_a_ref", nameToRefByFile.getOrDefault(jk.fileA() + "::" + jk.colA().toLowerCase(Locale.ROOT), jk.fileA() + ":unknown"));
            j.put("col_a_label", sanitizeLabel(jk.colA()));
            j.put("file_b_ref", jk.fileB());
            j.put("col_b_ref", nameToRefByFile.getOrDefault(jk.fileB() + "::" + jk.colB().toLowerCase(Locale.ROOT), jk.fileB() + ":unknown"));
            j.put("col_b_label", sanitizeLabel(jk.colB()));
            j.put("coverage_a_in_b_pct", Math.round(jk.coverageAInB() * 100));
            j.put("coverage_b_in_a_pct", Math.round(jk.coverageBInA() * 100));
            j.put("method", sanitizeCode(jk.method()));
            j.put("qualifying_direction", sanitizeCode(jk.qualifyingDirection()));
            j.put("needs_review", jk.needsReview());
            j.put("review_reasons", sanitizeStringList(jk.reviewReasons(), 5, 48));
            joinKeysMeta.add(j);
        }

        List<Map<String, Object>> qiSetsMeta = new ArrayList<>();
        for (V1Dtos.QuasiIdentifierSet qis : link.quasiIdentifierSets()) {
            List<Map<String, String>> cols = new ArrayList<>();
            for (String col : qis.columns()) {
                cols.add(Map.of(
                    "column_ref", nameToRefByFile.getOrDefault(qis.fileId() + "::" + col.toLowerCase(Locale.ROOT), qis.fileId() + ":unknown"),
                    "sanitized_label", sanitizeLabel(col)
                ));
            }
            qiSetsMeta.add(Map.of("file_ref", qis.fileId(), "quasi_identifier_columns", cols));
        }

        List<Map<String, Object>> riskScopesMeta = new ArrayList<>();
        for (V1Dtos.RiskScopeResult r : link.risk().results()) {
            List<String> qiLabels = r.qiColumns().stream().map(this::sanitizeLabel).toList();
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("scope", sanitizeCode(r.scope()));
            rm.put("file_ref", r.fileId());
            rm.put("qi_labels", qiLabels);
            rm.put("row_count", r.rowCount());
            rm.put("group_count", r.groupCount());
            rm.put("unique_rows", r.uniqueRows());
            rm.put("unique_ratio_pct", Math.round(r.uniqueRatio() * 1000.0) / 10.0);
            rm.put("k", r.k());
            rm.put("small_group_count", r.smallGroups() == null ? 0 : r.smallGroups().size());
            riskScopesMeta.add(rm);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("analysis_scope", "LINK_RISK");
        payload.put("file_count", session.getFiles().size());
        payload.put("base_file_ref", link.baseFileId());
        payload.put("join_keys", joinKeysMeta);
        payload.put("quasi_identifier_sets", qiSetsMeta);
        payload.put("risk_results", riskScopesMeta);

        StringBuilder fp = new StringBuilder("LINK_RISK|").append(link.linkedAt());
        if (replayOutput != null) {
            List<Map<String, Object>> replayStepsMeta = new ArrayList<>();
            for (V1ReplayEngine.Step step : replayOutput.steps()) {
                // Only send column/fact name and pool size — never step.label() which can contain cell values
                replayStepsMeta.add(Map.of(
                    "fact_column", sanitizeLabel(step.fact()),
                    "pool_size", step.poolSize()
                ));
            }
            payload.put("replay_funnel", Map.of(
                "target_file_ref", replayOutput.targetFileId(),
                "steps", replayStepsMeta,
                "final_pool_size", replayOutput.finalPoolSize(),
                "unique", replayOutput.unique()
            ));
            fp.append("|replay:").append(replayOutput.targetFileId())
                .append(":").append(replayOutput.steps().size())
                .append(":").append(replayOutput.finalPoolSize());
        }

        String json = serializeAndGuard(payload);
        return new SanitizedSnapshot("LINK_RISK", fp.toString(), json, refMap);
    }

    public SanitizedSnapshot buildPurposeRecommendationsSnapshot(
        SessionData session,
        SessionData.StoredFile targetFile,
        String recipientType,
        V1RuleConfig.Preset preset,
        List<String> neededFields
    ) {
        V1Dtos.ScanResultResponse scan = session.getScanResult();
        V1Dtos.LinkResultResponse link = session.getLinkResult();

        Set<String> joinColsLower = new HashSet<>();
        if (link != null) {
            for (V1Dtos.JoinKeyItem jk : link.joinKeys()) {
                if (jk.fileA().equals(targetFile.getFileId())) {
                    joinColsLower.add(jk.colA().toLowerCase(Locale.ROOT));
                }
                if (jk.fileB().equals(targetFile.getFileId())) {
                    joinColsLower.add(jk.colB().toLowerCase(Locale.ROOT));
                }
            }
        }
        Set<String> qiColsLower = new HashSet<>();
        if (link != null) {
            for (V1Dtos.QuasiIdentifierSet qis : link.quasiIdentifierSets()) {
                if (qis.fileId().equals(targetFile.getFileId())) {
                    for (String col : qis.columns()) {
                        qiColsLower.add(col.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        Set<String> neededLower = new HashSet<>();
        for (String nf : neededFields) {
            if (nf != null) {
                neededLower.add(nf.toLowerCase(Locale.ROOT));
            }
        }

        Map<String, ColumnRefMeta> refMap = new LinkedHashMap<>();
        List<Map<String, Object>> columnsMeta = new ArrayList<>();
        List<String> headers = targetFile.getHeaders();
        for (int i = 0; i < headers.size(); i++) {
            String colName = headers.get(i);
            String colRef = targetFile.getFileId() + ":c_" + (i + 1);
            String sanitized = sanitizeLabel(colName);
            V1Dtos.ScanFindingItem finding = findScanFinding(scan, targetFile.getFileId(), colName);
            boolean isJoinKey = joinColsLower.contains(colName.toLowerCase(Locale.ROOT));
            boolean isBlocking = isBlockingScanFinding(finding) || isJoinKey;
            boolean isQi = qiColsLower.contains(colName.toLowerCase(Locale.ROOT));
            boolean isNeeded = neededLower.contains(colName.toLowerCase(Locale.ROOT));

            refMap.put(colRef, new ColumnRefMeta(
                targetFile.getFileId(), colRef, colName, sanitized, toDeterministicStatus(finding), isBlocking
            ));

            ColumnStats stats = computeCoarseColumnStats(targetFile.getRows(), i);
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("column_ref", colRef);
            c.put("sanitized_label", sanitized);
            c.put("coarse_data_type", stats.coarseType());
            c.put("null_ratio_bucket", stats.nullBucket());
            c.put("uniqueness_ratio_bucket", stats.uniquenessBucket());
            c.put("needed_for_purpose", isNeeded);
            c.put("deterministic_flagged", finding != null && finding.flagged());
            c.put("deterministic_label", finding != null ? finding.label() : "clear");
            c.put("deterministic_confidence", finding != null ? finding.confidence() : null);
            c.put("is_join_key", isJoinKey);
            c.put("is_quasi_identifier", isQi);
            c.put("allowed_transforms", isBlocking
                ? List.of("DROP", "MASK")
                : List.of("KEEP", "DROP", "MASK", "GENERALIZE_NUMBER", "GENERALIZE_DATE", "MERGE_RARE"));
            columnsMeta.add(c);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("analysis_scope", "PURPOSE_RECOMMENDATIONS");
        payload.put("file_ref", targetFile.getFileId());
        payload.put("row_count_bucket", bucketRowCount(targetFile.getRows().size()));
        payload.put("recipient_type", sanitizeCode(recipientType));
        payload.put("threshold_preset", sanitizeCode(preset.id()));
        payload.put("k_threshold", preset.k());
        payload.put("columns", columnsMeta);

        if (link != null) {
            for (V1Dtos.RiskScopeResult r : link.risk().results()) {
                if (targetFile.getFileId().equals(r.fileId())) {
                    payload.put("file_risk_summary", Map.of(
                        "row_count", r.rowCount(),
                        "group_count", r.groupCount(),
                        "unique_rows", r.uniqueRows(),
                        "k", r.k()
                    ));
                    break;
                }
            }
        }

        if (session.getPurposeResponse() != null && targetFile.getFileId().equals(session.getPurposeResponse().fileId())) {
            V1Dtos.PurposeResponse pr = session.getPurposeResponse();
            payload.put("deterministic_before_metrics", Map.of(
                "direct_identifier_columns", pr.beforeMetrics().directIdentifierColumns(),
                "retained_join_keys", pr.beforeMetrics().retainedJoinKeys(),
                "rows_unique_on_declared_set", pr.beforeMetrics().rowsUniqueOnDeclaredSet(),
                "k", pr.beforeMetrics().k()
            ));
            List<Map<String, Object>> issuesMeta = new ArrayList<>();
            for (V1Dtos.IssueItem issue : pr.issues()) {
                issuesMeta.add(Map.of(
                    "check", sanitizeCode(issue.check()),
                    "severity", sanitizeCode(issue.severity()),
                    "column_label", issue.column() == null ? "" : sanitizeLabel(issue.column())
                ));
            }
            payload.put("deterministic_issues", issuesMeta);
        }

        String json = serializeAndGuard(payload);
        String fp = "PURPOSE|" + targetFile.getFileId() + "|" + recipientType + "|" + preset.id()
            + "|" + String.join(",", neededFields);
        return new SanitizedSnapshot("PURPOSE_RECOMMENDATIONS", fp, json, refMap);
    }

    /**
     * Sanitizes a spreadsheet column header so it cannot carry embedded personal identifiers,
     * control characters, or prompt-delimiter artifacts.
     */
    public String sanitizeLabel(String rawLabel) {
        if (rawLabel == null || rawLabel.isBlank()) {
            return "unnamed_column";
        }
        String cleaned = rawLabel
            .replaceAll("[\\p{Cntrl}]", " ")
            .replace("<", " ")
            .replace(">", " ")
            .replace("```", " ")
            .replace("\"\"\"", " ")
            .replaceAll("\\s+", " ")
            .trim();

        cleaned = EMAIL_PATTERN.matcher(cleaned).replaceAll("[REDACTED_EMAIL]");
        cleaned = PHONE_PATTERN.matcher(cleaned).replaceAll("[REDACTED_PHONE]");
        cleaned = PAN_PATTERN.matcher(cleaned).replaceAll("[REDACTED_PAN]");
        cleaned = AADHAAR_PATTERN.matcher(cleaned).replaceAll("[REDACTED_ID]");
        cleaned = USN_PATTERN.matcher(cleaned).replaceAll("[REDACTED_CODE]");

        if (cleaned.length() > MAX_LABEL_LENGTH) {
            cleaned = cleaned.substring(0, MAX_LABEL_LENGTH).trim();
        }
        return cleaned.isEmpty() ? "unnamed_column" : cleaned;
    }

    private String sanitizeCode(String code) {
        if (code == null || code.isBlank()) {
            return "unknown";
        }
        String cleaned = code.replaceAll("[^A-Za-z0-9_\\-.:]", "_");
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    private List<String> sanitizeStringList(List<String> values, int maxItems, int maxLen) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < values.size() && out.size() < maxItems; i++) {
            String s = sanitizeLabel(values.get(i));
            if (s.length() > maxLen) {
                s = s.substring(0, maxLen);
            }
            out.add(s);
        }
        return out;
    }

    private String serializeAndGuard(Map<String, Object> payload) {
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new V1ApiException(
                V1ErrorCode.AI_ANALYSIS_FAILED,
                "Failed to prepare sanitized metadata payload.",
                Map.of("reason", "METADATA_SERIALIZATION_ERROR")
            );
        }

        if (containsForbiddenSensitivePattern(json)) {
            throw new V1ApiException(
                V1ErrorCode.AI_ANALYSIS_FAILED,
                "Metadata payload failed egress privacy guard.",
                Map.of("reason", "PRIVACY_GUARD_BLOCKED")
            );
        }

        int size = json.getBytes(StandardCharsets.UTF_8).length;
        if (size > properties.getMaxRequestBytes()) {
            throw new V1ApiException(
                V1ErrorCode.AI_REQUEST_TOO_LARGE,
                "Prepared metadata exceeds maximum AI request size.",
                Map.of("max_bytes", properties.getMaxRequestBytes(), "actual_bytes", size)
            );
        }
        return json;
    }

    boolean containsForbiddenSensitivePattern(String json) {
        return EMAIL_PATTERN.matcher(json).find()
            || PHONE_PATTERN.matcher(json).find()
            || PAN_PATTERN.matcher(json).find()
            || AADHAAR_PATTERN.matcher(json).find();
    }

    private V1Dtos.ScanFindingItem findScanFinding(V1Dtos.ScanResultResponse scan, String fileId, String colName) {
        if (scan == null || scan.findings() == null) {
            return null;
        }
        for (V1Dtos.ScanFindingItem f : scan.findings()) {
            if (fileId.equals(f.fileId()) && colName.equals(f.column())) {
                return f;
            }
        }
        return null;
    }

    private String toDeterministicStatus(V1Dtos.ScanFindingItem finding) {
        if (finding == null) {
            return "UNKNOWN";
        }
        if (finding.flagged()) {
            return "CONFIRMED_FLAGGED";
        }
        if (finding.reasons() != null && finding.reasons().stream().anyMatch(r -> r.contains("checksum") || r.contains("cleared"))) {
            return "CLEARED_BY_RULES";
        }
        return "UNFLAGGED";
    }

    private boolean isBlockingScanFinding(V1Dtos.ScanFindingItem finding) {
        if (finding == null || !finding.flagged()) {
            return false;
        }
        return !("name".equalsIgnoreCase(finding.label()) && "low".equalsIgnoreCase(finding.confidence()));
    }

    private record ColumnStats(String coarseType, String nullBucket, String uniquenessBucket) {}

    private ColumnStats computeCoarseColumnStats(List<List<String>> rows, int colIdx) {
        if (rows == null || rows.isEmpty()) {
            return new ColumnStats("empty", "100%", "low (<10%)");
        }
        int total = rows.size();
        int nonEmpty = 0;
        int numericCount = 0;
        int dateCount = 0;
        int codeCount = 0;
        Set<String> distinctHashes = new HashSet<>();

        for (List<String> row : rows) {
            String raw = colIdx < row.size() ? row.get(colIdx) : null;
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String trimmed = raw.trim();
            nonEmpty++;
            distinctHashes.add(trimmed);
            if (NUMERIC_PATTERN.matcher(trimmed).matches()) {
                numericCount++;
            } else if (DATE_PATTERN.matcher(trimmed).matches()) {
                dateCount++;
            } else if (!trimmed.contains(" ") && trimmed.length() <= 24) {
                codeCount++;
            }
        }

        int nullCount = total - nonEmpty;
        double nullRatio = (double) nullCount / total;
        String nullBucket;
        if (nullCount == 0) nullBucket = "0%";
        else if (nullRatio <= 0.10) nullBucket = "1-10%";
        else if (nullRatio <= 0.50) nullBucket = "11-50%";
        else if (nullRatio < 1.0) nullBucket = "51-99%";
        else nullBucket = "100%";

        if (nonEmpty == 0) {
            return new ColumnStats("empty", nullBucket, "low (<10%)");
        }

        String coarseType;
        if ((double) numericCount / nonEmpty >= 0.85) coarseType = "numeric";
        else if ((double) dateCount / nonEmpty >= 0.85) coarseType = "date_like";
        else if ((double) codeCount / nonEmpty >= 0.80) coarseType = "code_or_id";
        else if (numericCount > 0 && codeCount > 0) coarseType = "mixed";
        else coarseType = "text";

        double uniqRatio = (double) distinctHashes.size() / nonEmpty;
        String uniqBucket;
        if (uniqRatio < 0.10) uniqBucket = "low (<10%)";
        else if (uniqRatio < 0.50) uniqBucket = "medium (10-50%)";
        else if (uniqRatio < 0.90) uniqBucket = "high (50-90%)";
        else uniqBucket = "very_high (>90%)";

        return new ColumnStats(coarseType, nullBucket, uniqBucket);
    }

    private String bucketRowCount(int count) {
        if (count <= 50) return "1-50";
        if (count <= 500) return "51-500";
        if (count <= 5_000) return "501-5000";
        return "5000+";
    }

    private String bucketCount(Integer count) {
        if (count == null || count <= 0) return "0";
        if (count <= 5) return "1-5";
        if (count <= 25) return "6-25";
        return "25+";
    }
}
