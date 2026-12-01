package com.datamap.v1.ai;

import com.datamap.v1.dto.V1Dtos;
import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.Map;

/**
 * Request and response DTOs for the optional /api/v1 AI Intelligence Layer.
 * Uses strict snake_case serialization and explicit null keys matching V1Dtos.
 */
public final class V1AiDtos {

    private V1AiDtos() {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiStatusResponse(
        boolean enabled,
        boolean configured,
        String provider,
        String model,
        boolean storeDisabled,
        int maxRequestsPerSession,
        List<String> metadataShared,
        List<String> metadataNeverShared,
        String consentNotice
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiReplayInput(
        V1Dtos.ReplayTarget target,
        List<String> facts
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiAnalyzeRequest(
        String scope,
        Boolean consentGranted,
        String fileId,
        String recipientType,
        List<String> neededFields,
        String thresholdPreset,
        AiReplayInput replay
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record SemanticColumnSuggestion(
        String fileId,
        String columnRef,
        String column,
        String suggestedCategory,
        String confidence,
        String reason,
        String recommendedAction,
        String source,
        boolean verified,
        String deterministicStatus
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiColumnExplanation(
        String fileId,
        String columnRef,
        String column,
        String explanation
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiScanInsights(
        String summary,
        List<SemanticColumnSuggestion> semanticSuggestions,
        List<AiColumnExplanation> columnExplanations,
        List<String> combinationRisks
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiLinkRiskInsights(
        String linkageSummary,
        String kAnonymityExplanation,
        String smallGroupsAndUniqueRowsExplanation,
        String replayExplanation
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiTransformRecommendation(
        String fileId,
        String columnRef,
        String column,
        String recommendedTransform,
        Map<String, Object> suggestedParams,
        String priority,
        String reason,
        String privacyImprovement,
        String utilityTradeoff,
        boolean advisoryOnly
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiPurposeInsights(
        String summary,
        List<AiTransformRecommendation> recommendations
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiAnalysisResponse(
        String sessionId,
        String scope,
        String generatedAt,
        String model,
        boolean cached,
        boolean consentGranted,
        String disclaimer,
        AiScanInsights scanInsights,
        AiLinkRiskInsights linkRiskInsights,
        AiPurposeInsights purposeInsights
    ) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiSessionInsightsResponse(
        String sessionId,
        boolean consentGranted,
        int requestsUsed,
        int requestsRemaining,
        AiAnalysisResponse scan,
        AiAnalysisResponse linkRisk,
        AiAnalysisResponse purposeRecommendations
    ) {}
}
