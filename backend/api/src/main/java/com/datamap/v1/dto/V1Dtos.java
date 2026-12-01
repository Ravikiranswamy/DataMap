package com.datamap.v1.dto;

import com.datamap.v1.config.V1RuleConfig;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.Map;

/**
 * All /api/v1 request and response DTOs in strict snake_case with explicit null serialization.
 */
public final class V1Dtos {

    private V1Dtos() {}

    // --- 6.1 System ---

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record HealthResponse(
        String status,
        String version,
        String rulesetVersion,
        String persistence
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PersistenceConfig(
        boolean enabled,
        List<String> stores,
        List<String> neverStores
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ConfigResponse(
        V1RuleConfig.Limits limits,
        List<V1RuleConfig.RecipientType> recipientTypes,
        List<V1RuleConfig.Preset> presets,
        boolean showQuasiIdentifierValues,
        PersistenceConfig persistence
    ) {}

    // --- 6.2 Sessions ---

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record SessionCreatedResponse(
        String sessionId,
        String state,
        String createdAt,
        String expiresAt
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record SessionProgress(
        boolean scanned,
        boolean linked,
        boolean purposeSet,
        int exportCount
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record SessionSnapshotResponse(
        String sessionId,
        String state,
        String createdAt,
        String expiresAt,
        String nextStep,
        List<FileSummary> files,
        SessionProgress progress
    ) {}

    // --- 6.3 Files ---

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FileColumnMeta(
        int ordinal,
        String name,
        String originalName
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FileWarning(
        String code,
        String detail
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FileSummary(
        String fileId,
        String name,
        String type,
        long sizeBytes,
        String sha256,
        int rowCount,
        int columnCount,
        List<FileColumnMeta> columns,
        List<FileWarning> warnings
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FilesStateResponse(
        String state,
        boolean downstreamCleared,
        List<FileSummary> files
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FileListResponse(
        List<FileSummary> files
    ) {}

    // --- 6.4 Scan ---

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ScanSummary(
        int files,
        int columnsScanned,
        int identifierColumns,
        int lowConfidenceColumns,
        int hiddenClues
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ClueItem(
        String type,
        List<String> reveals,
        String detail
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ScanFindingItem(
        String fileId,
        String column,
        int ordinal,
        boolean flagged,
        String label,
        String confidence,
        List<String> reasons,
        String explanation,
        List<ClueItem> clues,
        Map<String, Integer> hitCounts,
        String maskedSample
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ScanResultResponse(
        String state,
        String scannedAt,
        String rulesetVersion,
        long durationMs,
        ScanSummary summary,
        List<ScanFindingItem> findings
    ) {}

    // --- 6.5 Link & Risk ---

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record JoinKeyCounts(
        @JsonProperty("a_values") int aValues,
        @JsonProperty("a_in_b") int aInB,
        @JsonProperty("b_values") int bValues,
        @JsonProperty("b_in_a") int bInA
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record JoinKeyItem(
        String joinKeyId,
        String fileA,
        String colA,
        String fileB,
        String colB,
        @JsonProperty("coverage_a_in_b") double coverageAInB,
        @JsonProperty("coverage_b_in_a") double coverageBInA,
        JoinKeyCounts counts,
        String method,
        String qualifyingDirection,
        boolean needsReview,
        List<String> reviewReasons
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record QuasiIdentifierSet(
        String fileId,
        List<String> columns
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record SmallGroupItem(
        Map<String, String> values,
        int size
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record RiskScopeResult(
        String scope,
        String fileId,
        List<String> qiColumns,
        int rowCount,
        int groupCount,
        int uniqueRows,
        double uniqueRatio,
        int k,
        List<SmallGroupItem> smallGroups
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record RiskSection(
        int smallGroupLimit,
        List<RiskScopeResult> results
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record LinkResultResponse(
        String state,
        String linkedAt,
        String baseFileId,
        List<JoinKeyItem> joinKeys,
        List<QuasiIdentifierSet> quasiIdentifierSets,
        RiskSection risk
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record RiskRowItem(
        String rowRef,
        int groupSize,
        Map<String, String> values
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record RiskRowsResponse(
        String fileId,
        List<String> qiColumns,
        int totalUniqueRows,
        List<RiskRowItem> rows
    ) {}

    // --- 6.6 Replay ---

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ReplayTarget(
        String fileId,
        String rowRef
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ReplayRequest(
        ReplayTarget target,
        List<String> facts
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ReplayStep(
        String fact,
        int poolSize,
        String label
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ReplayResponse(
        ReplayTarget target,
        String baseFileId,
        List<ReplayStep> steps,
        int finalPoolSize,
        boolean unique,
        String disclaimer
    ) {}

    // --- 6.7 Purpose Lock ---

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PurposeRequest(
        String fileId,
        String recipientType,
        String purposeText,
        List<String> neededFields,
        String thresholdPreset,
        String scopeDepartment
    ) {
        public PurposeRequest(
            String fileId,
            String recipientType,
            String purposeText,
            List<String> neededFields,
            String thresholdPreset
        ) {
            this(fileId, recipientType, purposeText, neededFields, thresholdPreset, null);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record IssueItem(
        String check,
        String severity,
        String column,
        String detail
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record TransformPlanItem(
        String column,
        String op,
        Map<String, Object> params,
        String reason
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ReplayPoolEntry(
        String rowRef,
        Integer poolSize
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record MetricsSnapshot(
        int rowCount,
        int directIdentifierColumns,
        int retainedJoinKeys,
        List<String> declaredSet,
        int rowsUniqueOnDeclaredSet,
        int k,
        List<ReplayPoolEntry> replayPools
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PurposeResponse(
        String state,
        String fileId,
        String preset,
        @JsonProperty("k_threshold") int kThreshold,
        String verdict,
        List<IssueItem> issues,
        List<TransformPlanItem> proposedTransforms,
        MetricsSnapshot beforeMetrics
    ) {}

    // --- 6.8 Exports & 6.9 Receipt ---

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ExportRequest(
        List<TransformPlanItem> transforms,
        String format
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record TestRunItem(
        String id,
        String name,
        String result,
        String detail
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record TestNotRunItem(
        String id,
        String name,
        String reason
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ExportLinks(
        String download,
        String receipt,
        String receiptHtml
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ExportResultResponse(
        String exportId,
        String createdAt,
        String sourceFileId,
        String filename,
        String format,
        long sizeBytes,
        int rowCount,
        String sha256,
        String verdict,
        List<IssueItem> failingChecks,
        MetricsSnapshot beforeMetrics,
        MetricsSnapshot afterMetrics,
        List<TestRunItem> testsRun,
        List<TestNotRunItem> testsNotRun,
        ExportLinks links
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ExportListResponse(
        List<ExportResultResponse> exports
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ReceiptExportInfo(
        String filename,
        String format,
        int rowCount,
        String sha256
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ReceiptSourceInfo(
        String fileId,
        String name,
        String sha256,
        boolean unchangedAfterExport
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ReceiptContextInfo(
        String recipientType,
        String purposeText,
        String preset,
        @JsonProperty("k_threshold") int kThreshold
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record KeptFieldInfo(
        String column,
        String op,
        Map<String, Object> params
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record RemovedFieldInfo(
        String column,
        String reason
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ReleaseReceiptResponse(
        String releaseId,
        String createdAt,
        String rulesetVersion,
        ReceiptExportInfo export,
        ReceiptSourceInfo source,
        ReceiptContextInfo context,
        List<KeptFieldInfo> fieldsKept,
        List<RemovedFieldInfo> fieldsRemoved,
        MetricsSnapshot before,
        MetricsSnapshot after,
        List<TestRunItem> testsRun,
        List<TestNotRunItem> testsNotRun,
        String verdict,
        List<IssueItem> failingChecks,
        String disclaimer
    ) {}

    // --- 6.10 Previews (P2) ---

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PreviewColumnMeta(
        String name,
        String display
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PreviewRow(
        String rowRef,
        List<String> cells
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PreviewResponse(
        String fileId,
        List<PreviewColumnMeta> columns,
        List<PreviewRow> rows
    ) {}
}
