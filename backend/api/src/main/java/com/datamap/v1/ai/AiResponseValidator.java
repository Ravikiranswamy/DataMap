package com.datamap.v1.ai;

import com.datamap.v1.exception.V1ApiException;
import com.datamap.v1.exception.V1ErrorCode;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * JSON Schema provider and strict validator for Gemini structured outputs.
 * Treats all model output as untrusted data and rejects malformed, oversized,
 * out-of-vocabulary, or unknown-column-reference responses.
 */
@Component
public class AiResponseValidator {

    private static final int MAX_SUMMARY_CHARS = 1_500;
    private static final int MAX_ITEM_TEXT_CHARS = 600;
    private static final int MAX_LIST_ITEMS = 40;

    public static final Set<String> ALLOWED_SEMANTIC_CATEGORIES = Set.of(
        "POSSIBLE_PERSONAL_IDENTIFIER",
        "POSSIBLE_QUASI_IDENTIFIER",
        "POSSIBLE_SENSITIVE_ATTRIBUTE",
        "POSSIBLE_LINKING_KEY",
        "LIKELY_NON_SENSITIVE"
    );

    public static final Set<String> ALLOWED_CONFIDENCES = Set.of("HIGH", "MEDIUM", "LOW");

    public static final Set<String> ALLOWED_SEMANTIC_ACTIONS = Set.of(
        "REVIEW", "MASK", "GENERALIZE", "DROP", "KEEP"
    );

    public static final Set<String> ALLOWED_TRANSFORMS = Set.of(
        "KEEP", "DROP", "MASK", "GENERALIZE_NUMBER", "GENERALIZE_DATE", "MERGE_RARE"
    );

    private final ObjectMapper objectMapper;

    public AiResponseValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> scanSchema() {
        Map<String, Object> suggestionProps = new LinkedHashMap<>();
        suggestionProps.put("column_ref", Map.of("type", "string"));
        suggestionProps.put("suggested_category", Map.of("type", "string", "enum", List.copyOf(ALLOWED_SEMANTIC_CATEGORIES)));
        suggestionProps.put("confidence", Map.of("type", "string", "enum", List.copyOf(ALLOWED_CONFIDENCES)));
        suggestionProps.put("reason", Map.of("type", "string"));
        suggestionProps.put("recommended_action", Map.of("type", "string", "enum", List.copyOf(ALLOWED_SEMANTIC_ACTIONS)));

        Map<String, Object> explanationProps = new LinkedHashMap<>();
        explanationProps.put("column_ref", Map.of("type", "string"));
        explanationProps.put("explanation", Map.of("type", "string"));

        Map<String, Object> rootProps = new LinkedHashMap<>();
        rootProps.put("summary", Map.of("type", "string"));
        rootProps.put("semantic_suggestions", Map.of(
            "type", "array",
            "items", Map.of(
                "type", "object",
                "properties", suggestionProps,
                "required", List.of("column_ref", "suggested_category", "confidence", "reason", "recommended_action")
            )
        ));
        rootProps.put("column_explanations", Map.of(
            "type", "array",
            "items", Map.of(
                "type", "object",
                "properties", explanationProps,
                "required", List.of("column_ref", "explanation")
            )
        ));
        rootProps.put("combination_risks", Map.of(
            "type", "array",
            "items", Map.of("type", "string")
        ));

        return Map.of(
            "type", "object",
            "properties", rootProps,
            "required", List.of("summary", "semantic_suggestions", "column_explanations", "combination_risks")
        );
    }

    public Map<String, Object> linkRiskSchema() {
        Map<String, Object> rootProps = new LinkedHashMap<>();
        rootProps.put("linkage_summary", Map.of("type", "string"));
        rootProps.put("k_anonymity_explanation", Map.of("type", "string"));
        rootProps.put("small_groups_and_unique_rows_explanation", Map.of("type", "string"));
        rootProps.put("replay_explanation", Map.of("type", "string"));

        return Map.of(
            "type", "object",
            "properties", rootProps,
            "required", List.of("linkage_summary", "k_anonymity_explanation", "small_groups_and_unique_rows_explanation")
        );
    }

    public Map<String, Object> purposeRecommendationsSchema() {
        Map<String, Object> recProps = new LinkedHashMap<>();
        recProps.put("column_ref", Map.of("type", "string"));
        recProps.put("recommended_transform", Map.of("type", "string", "enum", List.copyOf(ALLOWED_TRANSFORMS)));
        recProps.put("priority", Map.of("type", "string", "enum", List.copyOf(ALLOWED_CONFIDENCES)));
        recProps.put("reason", Map.of("type", "string"));
        recProps.put("privacy_improvement", Map.of("type", "string"));
        recProps.put("utility_tradeoff", Map.of("type", "string"));
        recProps.put("band", Map.of("type", "integer"));
        recProps.put("date_granularity", Map.of("type", "string", "enum", List.of("year", "month")));
        recProps.put("min_count", Map.of("type", "integer"));

        Map<String, Object> rootProps = new LinkedHashMap<>();
        rootProps.put("summary", Map.of("type", "string"));
        rootProps.put("recommendations", Map.of(
            "type", "array",
            "items", Map.of(
                "type", "object",
                "properties", recProps,
                "required", List.of("column_ref", "recommended_transform", "priority", "reason", "privacy_improvement", "utility_tradeoff")
            )
        ));

        return Map.of(
            "type", "object",
            "properties", rootProps,
            "required", List.of("summary", "recommendations")
        );
    }

    public V1AiDtos.AiScanInsights validateScanInsights(
        String rawJson,
        Map<String, AiMetadataSanitizer.ColumnRefMeta> columnRefs
    ) {
        JsonNode root = parseObject(rawJson);
        String summary = requireBoundedText(root, "summary", MAX_SUMMARY_CHARS);

        JsonNode sugArr = requireArray(root, "semantic_suggestions");
        List<V1AiDtos.SemanticColumnSuggestion> suggestions = new ArrayList<>();
        for (JsonNode item : sugArr) {
            if (suggestions.size() >= MAX_LIST_ITEMS) break;
            AiMetadataSanitizer.ColumnRefMeta meta = requireColumnRef(item, columnRefs);
            String category = requireEnum(item, "suggested_category", ALLOWED_SEMANTIC_CATEGORIES);
            String confidence = requireEnum(item, "confidence", ALLOWED_CONFIDENCES);
            String action = requireEnum(item, "recommended_action", ALLOWED_SEMANTIC_ACTIONS);
            String reason = requireBoundedText(item, "reason", MAX_ITEM_TEXT_CHARS);
            suggestions.add(new V1AiDtos.SemanticColumnSuggestion(
                meta.fileId(),
                meta.columnRef(),
                meta.originalColumnName(),
                category,
                confidence,
                reason,
                action,
                "AI_SUGGESTION",
                false,
                meta.deterministicStatus()
            ));
        }

        JsonNode expArr = requireArray(root, "column_explanations");
        List<V1AiDtos.AiColumnExplanation> explanations = new ArrayList<>();
        for (JsonNode item : expArr) {
            if (explanations.size() >= MAX_LIST_ITEMS) break;
            AiMetadataSanitizer.ColumnRefMeta meta = requireColumnRef(item, columnRefs);
            String explanation = requireBoundedText(item, "explanation", MAX_ITEM_TEXT_CHARS);
            explanations.add(new V1AiDtos.AiColumnExplanation(
                meta.fileId(), meta.columnRef(), meta.originalColumnName(), explanation
            ));
        }

        JsonNode combArr = requireArray(root, "combination_risks");
        List<String> combinationRisks = new ArrayList<>();
        for (JsonNode item : combArr) {
            if (combinationRisks.size() >= 10) break;
            if (!item.isString()) {
                throw invalid("combination_risks entries must be strings.");
            }
            combinationRisks.add(cleanBoundedString(item.asText(), MAX_ITEM_TEXT_CHARS, "combination_risks"));
        }

        return new V1AiDtos.AiScanInsights(summary, suggestions, explanations, combinationRisks);
    }

    public V1AiDtos.AiLinkRiskInsights validateLinkRiskInsights(String rawJson, boolean expectReplay) {
        JsonNode root = parseObject(rawJson);
        String linkageSummary = requireBoundedText(root, "linkage_summary", MAX_SUMMARY_CHARS);
        String kExplanation = requireBoundedText(root, "k_anonymity_explanation", MAX_SUMMARY_CHARS);
        String smallGroupsExp = requireBoundedText(root, "small_groups_and_unique_rows_explanation", MAX_SUMMARY_CHARS);
        String replayExp = null;
        if (root.hasNonNull("replay_explanation")) {
            String rawReplay = root.get("replay_explanation").asText("").trim();
            if (!rawReplay.isEmpty()) {
                replayExp = cleanBoundedString(rawReplay, MAX_SUMMARY_CHARS, "replay_explanation");
            }
        }
        if (expectReplay && replayExp == null) {
            throw invalid("replay_explanation is required when replay context is provided.");
        }
        return new V1AiDtos.AiLinkRiskInsights(linkageSummary, kExplanation, smallGroupsExp, replayExp);
    }

    public V1AiDtos.AiPurposeInsights validatePurposeInsights(
        String rawJson,
        Map<String, AiMetadataSanitizer.ColumnRefMeta> columnRefs
    ) {
        JsonNode root = parseObject(rawJson);
        String summary = requireBoundedText(root, "summary", MAX_SUMMARY_CHARS);
        JsonNode recArr = requireArray(root, "recommendations");

        List<V1AiDtos.AiTransformRecommendation> recs = new ArrayList<>();
        for (JsonNode item : recArr) {
            if (recs.size() >= MAX_LIST_ITEMS) break;
            AiMetadataSanitizer.ColumnRefMeta meta = requireColumnRef(item, columnRefs);
            String transform = requireEnum(item, "recommended_transform", ALLOWED_TRANSFORMS);
            if (meta.blockingIdentifierOrJoinKey() && !("DROP".equals(transform) || "MASK".equals(transform))) {
                throw invalid("AI recommended an unsafe transform (" + transform + ") for a confirmed identifier or join key.");
            }
            String priority = requireEnum(item, "priority", ALLOWED_CONFIDENCES);
            String reason = requireBoundedText(item, "reason", MAX_ITEM_TEXT_CHARS);
            String privacyImp = requireBoundedText(item, "privacy_improvement", MAX_ITEM_TEXT_CHARS);
            String utilityTradeoff = requireBoundedText(item, "utility_tradeoff", MAX_ITEM_TEXT_CHARS);

            Map<String, Object> params = buildValidatedParams(transform, item);
            recs.add(new V1AiDtos.AiTransformRecommendation(
                meta.fileId(),
                meta.columnRef(),
                meta.originalColumnName(),
                transform.toLowerCase(Locale.ROOT),
                params,
                priority,
                reason,
                privacyImp,
                utilityTradeoff,
                true
            ));
        }

        return new V1AiDtos.AiPurposeInsights(summary, recs);
    }

    private Map<String, Object> buildValidatedParams(String transform, JsonNode item) {
        Map<String, Object> params = new LinkedHashMap<>();
        switch (transform) {
            case "GENERALIZE_NUMBER" -> {
                int band = item.hasNonNull("band") && item.get("band").isNumber()
                    ? Math.max(1, Math.min(10_000_000, item.get("band").asInt()))
                    : 20_000;
                params.put("band", band);
            }
            case "GENERALIZE_DATE" -> {
                String to = item.hasNonNull("date_granularity") ? item.get("date_granularity").asText("").trim().toLowerCase(Locale.ROOT) : "year";
                if (!"year".equals(to) && !"month".equals(to)) {
                    to = "year";
                }
                params.put("to", to);
            }
            case "MERGE_RARE" -> {
                int minCount = item.hasNonNull("min_count") && item.get("min_count").isNumber()
                    ? Math.max(2, Math.min(1_000, item.get("min_count").asInt()))
                    : 5;
                params.put("min_count", minCount);
                params.put("label", "Other");
            }
            default -> {
                // KEEP, DROP, MASK have no parameters
            }
        }
        return params;
    }

    private JsonNode parseObject(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            throw invalid("AI response was empty.");
        }
        try {
            JsonNode node = objectMapper.readTree(rawJson);
            if (!node.isObject()) {
                throw invalid("AI response root must be a JSON object.");
            }
            return node;
        } catch (V1ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw invalid("AI response was not valid JSON.");
        }
    }

    private JsonNode requireArray(JsonNode parent, String field) {
        JsonNode node = parent.get(field);
        if (node == null || !node.isArray()) {
            throw invalid("Missing or non-array field: " + field);
        }
        return node;
    }

    private AiMetadataSanitizer.ColumnRefMeta requireColumnRef(
        JsonNode item,
        Map<String, AiMetadataSanitizer.ColumnRefMeta> columnRefs
    ) {
        String ref = requireBoundedText(item, "column_ref", 64);
        AiMetadataSanitizer.ColumnRefMeta meta = columnRefs.get(ref);
        if (meta == null) {
            throw invalid("AI response referenced an unknown column_ref: " + ref);
        }
        return meta;
    }

    private String requireEnum(JsonNode item, String field, Set<String> allowed) {
        String value = requireBoundedText(item, field, 64).toUpperCase(Locale.ROOT);
        if (!allowed.contains(value)) {
            throw invalid("Unsupported value '" + value + "' for field '" + field + "'.");
        }
        return value;
    }

    private String requireBoundedText(JsonNode parent, String field, int maxChars) {
        JsonNode node = parent.get(field);
        if (node == null || !node.isString()) {
            throw invalid("Missing or non-string field: " + field);
        }
        return cleanBoundedString(node.asText(), maxChars, field);
    }

    private String cleanBoundedString(String value, int maxChars, String field) {
        String cleaned = value
            .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", " ")
            .replace("<", "")
            .replace(">", "")
            .trim();
        if (cleaned.isEmpty()) {
            throw invalid("Field '" + field + "' must not be blank.");
        }
        if (cleaned.length() > maxChars) {
            cleaned = cleaned.substring(0, maxChars).trim();
        }
        return cleaned;
    }

    private V1ApiException invalid(String message) {
        return new V1ApiException(
            V1ErrorCode.AI_INVALID_RESPONSE,
            message,
            Map.of("reason", "AI_INVALID_RESPONSE")
        );
    }
}
