package com.datamap.engine.v1;

import com.datamap.engine.detector.AadhaarDetector;
import com.datamap.engine.detector.EmailDetector;
import com.datamap.engine.detector.PanDetector;
import com.datamap.engine.enums.IdentifierType;
import com.datamap.engine.masker.Masker;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java engine for Purpose Lock proposal, column/group transformations,
 * and post-release verification.
 */
public class V1MinimizerAndVerifierEngine {

    private static final Pattern PERSONAL_PHONE = Pattern.compile("(?<!\\d)[6-9]\\d{9}(?!\\d)");
    private static final Pattern PERSONAL_EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PERSONAL_AADHAAR = Pattern.compile("(?<!\\d)[2-9]\\d{3}(?:[\\s-]?\\d{4}){2}(?!\\d)");
    private static final Pattern PERSONAL_PAN = Pattern.compile("\\b[A-Z]{5}\\d{4}[A-Z]\\b", Pattern.CASE_INSENSITIVE);

    private final AadhaarDetector aadhaarDetector = new AadhaarDetector();
    private final PanDetector panDetector = new PanDetector();
    private final EmailDetector emailDetector = new EmailDetector();

    private static final Set<String> ALLOWED_OPS = Set.of(
        "keep", "drop", "mask", "generalize_number", "generalize_date", "merge_rare"
    );

    public static class PlanValidationException extends RuntimeException {
        private final String column;
        private final String reason;

        public PlanValidationException(String column, String reason, String message) {
            super(message);
            this.column = column;
            this.reason = reason;
        }

        public String getColumn() { return column; }
        public String getReason() { return reason; }
    }

    public record Issue(String check, String severity, String column, String detail) {}

    public record TransformOp(String column, String op, Map<String, Object> params, String reason) {}

    public record ReplayPool(String rowRef, Integer poolSize) {}

    public record Metrics(
        int rowCount,
        int directIdentifierColumns,
        int retainedJoinKeys,
        List<String> declaredSet,
        int rowsUniqueOnDeclaredSet,
        int k,
        List<ReplayPool> replayPools
    ) {}

    public record PurposeProposal(
        String verdict,
        List<Issue> issues,
        List<TransformOp> proposedTransforms,
        Metrics beforeMetrics
    ) {}

    public record TransformedTable(
        List<String> headers,
        List<List<String>> rows,
        List<String> rowRefs,
        List<Boolean> numericFlags,
        List<TransformOp> appliedPlan
    ) {}

    public boolean containsPersonalDataInPurpose(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return PERSONAL_PHONE.matcher(text).find()
            || PERSONAL_EMAIL.matcher(text).find()
            || PERSONAL_AADHAAR.matcher(text).find()
            || PERSONAL_PAN.matcher(text).find();
    }

    public PurposeProposal propose(
        V1LinkageAndRiskEngine.TableSpec targetFile,
        List<V1DetectionEngine.Finding> fileFindings,
        Set<String> joinKeyColumnsInFile,
        List<String> fileQiColumns,
        List<String> neededFields,
        int kThreshold
    ) {
        Map<String, V1DetectionEngine.Finding> findingByCol = new LinkedHashMap<>();
        for (V1DetectionEngine.Finding f : fileFindings) {
            findingByCol.put(f.column(), f);
        }

        Set<String> neededSet = new LinkedHashSet<>(neededFields);
        Set<String> qiSet = new LinkedHashSet<>(fileQiColumns);

        // Compute before metrics on declared_set (needed_fields restricted to QI columns)
        List<String> declaredSet = new ArrayList<>();
        for (String h : targetFile.headers()) {
            if (neededSet.contains(h) && qiSet.contains(h)) {
                declaredSet.add(h);
            }
        }
        Metrics beforeMetrics = computeMetrics(
            targetFile,
            fileFindings,
            joinKeyColumnsInFile,
            declaredSet,
            null
        );

        List<Issue> issues = new ArrayList<>();
        List<TransformOp> plan = new ArrayList<>();

        for (String col : targetFile.headers()) {
            V1DetectionEngine.Finding f = findingByCol.get(col);
            boolean isDirectId = isBlockingIdentifier(f);
            boolean isJoinKey = joinKeyColumnsInFile.contains(col.toLowerCase(Locale.ROOT));
            boolean isFreeText = f != null && "free_text".equals(f.label());
            boolean isOutlierPii = f != null && "outlier_pii".equals(f.label());
            boolean hasSocialClue = f != null && f.clues().stream()
                .anyMatch(c -> "implies_social_category".equals(c.type()));
            boolean hasSensitiveHrClue = f != null && f.clues().stream()
                .anyMatch(c -> "implies_sensitive_hr_attribute".equals(c.type()));

            if (isJoinKey) {
                issues.add(new Issue("JOIN_KEY_PRESENT", "blocking", col, col + " links this file to other uploaded files."));
            }
            if (isFreeText) {
                issues.add(new Issue("FREE_TEXT_IDENTIFIER", "blocking", col, "Free text contains phone numbers and/or email addresses."));
            } else if (isOutlierPii && !isJoinKey) {
                issues.add(new Issue(
                    "OUTLIER_PII_DETECTED",
                    "blocking",
                    col,
                    col + " contains leaked personal data in outlier row(s) — mask leaked cells to keep clean values."
                ));
            } else if (isDirectId && !isJoinKey) {
                issues.add(new Issue("DIRECT_IDENTIFIER_PRESENT", "blocking", col, col + " contains direct identifier values."));
            }
            if (hasSocialClue) {
                issues.add(new Issue("IMPLIES_SOCIAL_CATEGORY", "warning", col, "The scheme name implies a social category."));
            }
            if (hasSensitiveHrClue) {
                issues.add(new Issue("IMPLIES_CONFIDENTIAL_HR_ATTRIBUTE", "warning", col, "Benefit plan names may reveal employee health, maternity, or protected attributes."));
            }

            if ((isDirectId || isJoinKey) && neededSet.contains(col) && !(isOutlierPii && !isJoinKey)) {
                issues.add(new Issue(
                    "NEEDED_FIELD_FORCED_DROP",
                    "blocking",
                    col,
                    col + " is an identifier or join key and must be dropped."
                ));
            }

            if (!neededSet.contains(col)) {
                plan.add(new TransformOp(col, "drop", Map.of(), "not_needed"));
            } else if (isJoinKey) {
                plan.add(new TransformOp(col, "drop", Map.of(), "join_key"));
            } else if (isOutlierPii) {
                plan.add(new TransformOp(col, "mask", Map.of(), "outlier_cell_pii_mask"));
            } else if (isDirectId) {
                plan.add(new TransformOp(col, "drop", Map.of(), "direct_identifier"));
            } else if (isNumericColumn(targetFile, col)) {
                plan.add(new TransformOp(col, "generalize_number", Map.of("band", defaultNumericBand(col)), "default_generalization"));
            } else if (isDateColumn(col)) {
                plan.add(new TransformOp(col, "generalize_date", Map.of("to", "year"), "default_generalization"));
            } else {
                plan.add(new TransformOp(col, "keep", Map.of(), "needed"));
            }
        }

        if (beforeMetrics.rowsUniqueOnDeclaredSet() > 0) {
            issues.add(new Issue(
                "UNIQUE_ROWS_ON_DECLARED_SET",
                "blocking",
                null,
                beforeMetrics.rowsUniqueOnDeclaredSet() + " rows are unique on the declared set."
            ));
        }
        if (beforeMetrics.k() < kThreshold) {
            issues.add(new Issue(
                "K_BELOW_THRESHOLD",
                "blocking",
                null,
                "Minimum equivalence group size k=" + beforeMetrics.k() + " is below target k=" + kThreshold + "."
            ));
        }

        // Iteratively refine kept categorical columns with merge_rare so k >= kThreshold when achievable
        plan = refinePlanForK(targetFile, plan, declaredSet, kThreshold, issues);

        String verdict = issues.stream().anyMatch(i -> "blocking".equals(i.severity()))
            ? "NEEDS_CHANGES"
            : "PASSED_TESTED_SCENARIOS";

        return new PurposeProposal(verdict, issues, plan, beforeMetrics);
    }

    private List<TransformOp> refinePlanForK(
        V1LinkageAndRiskEngine.TableSpec targetFile,
        List<TransformOp> initialPlan,
        List<String> declaredSet,
        int kThreshold,
        List<Issue> issues
    ) {
        List<TransformOp> current = new ArrayList<>(initialPlan);
        if (declaredSet.isEmpty() || targetFile.rows().isEmpty()) {
            return current;
        }
        if (simulateMinK(targetFile, current, declaredSet) >= kThreshold) {
            return current;
        }

        // Apply merge_rare on categorical kept columns in declaredSet (e.g., department, scheme)
        for (int i = 0; i < current.size(); i++) {
            TransformOp op = current.get(i);
            if ("keep".equals(op.op()) && declaredSet.contains(op.column())) {
                current.set(i, new TransformOp(
                    op.column(),
                    "merge_rare",
                    Map.of("min_count", Math.max(2, kThreshold), "label", "Other"),
                    "raise_k"
                ));
                if (simulateMinK(targetFile, current, declaredSet) >= kThreshold) {
                    return current;
                }
            }
        }

        // If still < kThreshold because of numeric band + category combination, widen numeric band progressively
        for (int candidateBand : new int[]{50000, 200000, 500000}) {
            boolean changed = false;
            for (int i = 0; i < current.size(); i++) {
                TransformOp op = current.get(i);
                if ("generalize_number".equals(op.op())) {
                    int existingBand = ((Number) op.params().getOrDefault("band", 20000)).intValue();
                    if (candidateBand > existingBand) {
                        current.set(i, new TransformOp(
                            op.column(),
                            "generalize_number",
                            Map.of("band", candidateBand),
                            "raise_k"
                        ));
                        changed = true;
                    }
                }
            }
            if (changed && simulateMinK(targetFile, current, declaredSet) >= kThreshold) {
                return current;
            }
        }

        // If still < kThreshold, also merge rare combinations iteratively or drop least-needed QI
        for (int i = current.size() - 1; i >= 0; i--) {
            TransformOp op = current.get(i);
            if (!"drop".equals(op.op()) && declaredSet.contains(op.column())) {
                current.set(i, new TransformOp(op.column(), "drop", Map.of(), "raise_k_fallback"));
                if (simulateMinK(targetFile, current, declaredSet) >= kThreshold) {
                    issues.add(new Issue(
                        "K_BELOW_THRESHOLD",
                        "warning",
                        op.column(),
                        "Proposed dropping " + op.column() + " so remaining groups reach k=" + kThreshold + "."
                    ));
                    return current;
                }
            }
        }
        return current;
    }

    private int simulateMinK(
        V1LinkageAndRiskEngine.TableSpec source,
        List<TransformOp> plan,
        List<String> declaredSet
    ) {
        TransformedTable transformed = applyPlan(source, plan, Set.of(), Set.of(), true);
        List<String> remaining = new ArrayList<>();
        for (String col : declaredSet) {
            if (transformed.headers().contains(col)) {
                remaining.add(col);
            }
        }
        return computeGroupStats(transformed.headers(), transformed.rows(), remaining).minK();
    }

    public TransformedTable applyPlan(
        V1LinkageAndRiskEngine.TableSpec source,
        List<TransformOp> suppliedPlan,
        Set<String> blockingIdentifierCols,
        Set<String> joinKeyCols,
        boolean skipValidation
    ) {
        return applyPlan(source, suppliedPlan, blockingIdentifierCols, joinKeyCols, Set.of(), skipValidation);
    }

    public TransformedTable applyPlan(
        V1LinkageAndRiskEngine.TableSpec source,
        List<TransformOp> suppliedPlan,
        Set<String> blockingIdentifierCols,
        Set<String> joinKeyCols,
        Set<String> outlierPiiCols,
        boolean skipValidation
    ) {
        Set<String> normalizedOutlierCols = new HashSet<>();
        if (outlierPiiCols != null) {
            for (String col : outlierPiiCols) {
                if (col != null) {
                    normalizedOutlierCols.add(col.toLowerCase(Locale.ROOT));
                }
            }
        }
        Map<String, Integer> sourceIdxMap = new LinkedHashMap<>();
        for (int i = 0; i < source.headers().size(); i++) {
            sourceIdxMap.put(source.headers().get(i), i);
        }

        Set<String> seenCols = new HashSet<>();
        List<TransformOp> normalizedPlan = new ArrayList<>();

        for (TransformOp item : suppliedPlan) {
            String col = item.column();
            if (!skipValidation) {
                if (col == null || !sourceIdxMap.containsKey(col)) {
                    throw new PlanValidationException(col, "UNKNOWN_COLUMN", "Unknown column in transform plan: " + col);
                }
                if (!seenCols.add(col)) {
                    throw new PlanValidationException(col, "DUPLICATE_COLUMN", "Duplicate column in transform plan: " + col);
                }
                if (item.op() == null || !ALLOWED_OPS.contains(item.op())) {
                    throw new PlanValidationException(col, "UNSUPPORTED_OP", "Unsupported operation: " + item.op());
                }
                boolean mustDropOrMask = blockingIdentifierCols.contains(col.toLowerCase(Locale.ROOT))
                    || joinKeyCols.contains(col.toLowerCase(Locale.ROOT));
                if (mustDropOrMask && !"drop".equals(item.op()) && !"mask".equals(item.op())) {
                    throw new PlanValidationException(
                        col,
                        "IDENTIFIER_MUST_BE_DROPPED_OR_MASKED",
                        "Direct identifier or join key must be dropped or masked: " + col
                    );
                }
                validateOpParams(source, col, item);
            }
            if (!"drop".equals(item.op())) {
                normalizedPlan.add(item);
            }
        }

        if (!skipValidation && normalizedPlan.isEmpty()) {
            throw new PlanValidationException(null, "EMPTY_OUTPUT", "Transform plan drops every column.");
        }

        // Precompute rare-value counts for merge_rare columns
        Map<String, Set<String>> rareValuesByCol = new HashMap<>();
        Map<String, String> rareLabelByCol = new HashMap<>();
        for (TransformOp item : normalizedPlan) {
            if ("merge_rare".equals(item.op())) {
                int minCount = ((Number) item.params().get("min_count")).intValue();
                String label = String.valueOf(item.params().get("label"));
                int cIdx = sourceIdxMap.get(item.column());
                Map<String, Integer> counts = new HashMap<>();
                for (List<String> row : source.rows()) {
                    String val = safe(cIdx < row.size() ? row.get(cIdx) : "");
                    counts.merge(val, 1, Integer::sum);
                }
                Set<String> rare = new HashSet<>();
                for (Map.Entry<String, Integer> e : counts.entrySet()) {
                    if (e.getValue() < minCount) {
                        rare.add(e.getKey());
                    }
                }
                rareValuesByCol.put(item.column(), rare);
                rareLabelByCol.put(item.column(), label);
            }
        }

        List<String> outHeaders = normalizedPlan.stream().map(TransformOp::column).toList();
        List<Boolean> numericFlags = normalizedPlan.stream()
            .map(op -> "keep".equals(op.op()) && isNumericColumn(source, op.column()))
            .toList();

        List<List<String>> outRows = new ArrayList<>(source.rows().size());
        for (List<String> row : source.rows()) {
            List<String> outRow = new ArrayList<>(normalizedPlan.size());
            for (TransformOp op : normalizedPlan) {
                int cIdx = sourceIdxMap.get(op.column());
                String raw = (cIdx < row.size() && row.get(cIdx) != null) ? row.get(cIdx) : "";
                boolean isOutlierCol = normalizedOutlierCols.contains(op.column().toLowerCase(Locale.ROOT));
                String val = applyOpToCell(raw, op, rareValuesByCol, rareLabelByCol, isOutlierCol);
                outRow.add(val);
            }
            outRows.add(outRow);
        }

        return new TransformedTable(outHeaders, outRows, List.copyOf(source.rowRefs()), numericFlags, normalizedPlan);
    }

    public Metrics computeMetrics(
        V1LinkageAndRiskEngine.TableSpec table,
        List<V1DetectionEngine.Finding> findings,
        Set<String> joinKeyCols,
        List<String> declaredSet,
        List<String> fixedReplayRowRefs
    ) {
        int directIds = 0;
        int retainedJks = 0;
        for (V1DetectionEngine.Finding f : findings) {
            if (isBlockingIdentifier(f)) {
                directIds++;
            }
            if (joinKeyCols.contains(f.column().toLowerCase(Locale.ROOT))) {
                retainedJks++;
            }
        }

        List<String> activeDeclared = new ArrayList<>();
        for (String d : declaredSet) {
            if (table.headers().contains(d)) {
                activeDeclared.add(d);
            }
        }

        GroupStats stats = computeGroupStats(table.headers(), table.rows(), activeDeclared);

        List<ReplayPool> replayPools = new ArrayList<>();
        if (fixedReplayRowRefs == null) {
            // Pick 3 riskiest rows (lowest group size, ties in file order)
            List<Map.Entry<String, Integer>> indexed = new ArrayList<>(table.rows().size());
            for (int i = 0; i < table.rows().size(); i++) {
                indexed.add(Map.entry(table.rowRefs().get(i), stats.rowGroupSizes().get(i)));
            }
            indexed.sort(Comparator.comparingInt(Map.Entry::getValue));
            for (int i = 0; i < Math.min(3, indexed.size()); i++) {
                replayPools.add(new ReplayPool(indexed.get(i).getKey(), indexed.get(i).getValue()));
            }
        } else {
            for (String ref : fixedReplayRowRefs) {
                int idx = table.rowRefs().indexOf(ref);
                Integer pool = (idx >= 0 && idx < stats.rowGroupSizes().size())
                    ? stats.rowGroupSizes().get(idx)
                    : null;
                replayPools.add(new ReplayPool(ref, pool));
            }
        }

        return new Metrics(
            table.rows().size(),
            directIds,
            retainedJks,
            activeDeclared,
            stats.uniqueRows(),
            stats.minK(),
            replayPools
        );
    }

    private void validateOpParams(V1LinkageAndRiskEngine.TableSpec source, String col, TransformOp item) {
        Map<String, Object> params = item.params() == null ? Map.of() : item.params();
        switch (item.op()) {
            case "generalize_number" -> {
                if (!isNumericColumn(source, col)) {
                    throw new PlanValidationException(col, "TYPE_MISMATCH", "Column is not numeric: " + col);
                }
                Object b = params.get("band");
                if (!(b instanceof Number n) || n.intValue() <= 0) {
                    throw new PlanValidationException(col, "BAD_PARAMS", "generalize_number requires positive integer 'band'.");
                }
            }
            case "generalize_date" -> {
                Object to = params.get("to");
                if (!"year".equals(to) && !"month".equals(to)) {
                    throw new PlanValidationException(col, "BAD_PARAMS", "generalize_date requires 'to' = 'year' or 'month'.");
                }
            }
            case "merge_rare" -> {
                Object mc = params.get("min_count");
                Object lbl = params.get("label");
                if (!(mc instanceof Number n) || n.intValue() < 2
                    || !(lbl instanceof String s) || s.isBlank() || s.length() > 32) {
                    throw new PlanValidationException(col, "BAD_PARAMS", "merge_rare requires min_count >= 2 and non-blank label <= 32 chars.");
                }
            }
            default -> {
                // keep, drop, mask take no mandatory params
            }
        }
    }

    private String applyOpToCell(
        String raw,
        TransformOp op,
        Map<String, Set<String>> rareValuesByCol,
        Map<String, String> rareLabelByCol,
        boolean preserveNonPiiOnMask
    ) {
        return switch (op.op()) {
            case "keep" -> raw;
            case "mask" -> maskCellValue(raw, preserveNonPiiOnMask);
            case "generalize_number" -> {
                String trimmed = raw.trim();
                if (trimmed.isEmpty()) yield "";
                try {
                    long val = new BigDecimal(trimmed).longValue();
                    long band = ((Number) op.params().get("band")).longValue();
                    long low = (val / band) * band;
                    long high = low + band - 1;
                    yield low + "-" + high;
                } catch (Exception e) {
                    yield raw;
                }
            }
            case "generalize_date" -> {
                String trimmed = raw.trim();
                if (trimmed.length() < 4) yield raw;
                String to = String.valueOf(op.params().get("to"));
                if ("month".equals(to) && trimmed.length() >= 7) {
                    yield trimmed.substring(0, 7);
                }
                yield trimmed.substring(0, 4);
            }
            case "merge_rare" -> {
                Set<String> rare = rareValuesByCol.getOrDefault(op.column(), Set.of());
                yield rare.contains(raw.trim()) ? rareLabelByCol.get(op.column()) : raw;
            }
            default -> raw;
        };
    }

    private String maskCellValue(String raw, boolean preserveNonPii) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (preserveNonPii) {
            return redactEmbeddedPii(raw);
        }
        if (aadhaarDetector.isChecksumValid(trimmed)) {
            return Masker.maskAadhaar(trimmed);
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (panDetector.matchesFormat(upper)) {
            return Masker.maskPan(upper);
        }
        if (emailDetector.matchesFormat(trimmed)) {
            return Masker.maskEmail(trimmed);
        }
        if (PERSONAL_PHONE.matcher(trimmed).matches()) {
            return Masker.maskPhone(trimmed);
        }
        return Masker.maskGeneric(trimmed);
    }

    private String redactEmbeddedPii(String raw) {
        String current = replaceMatches(
            raw,
            PERSONAL_AADHAAR,
            match -> aadhaarDetector.isChecksumValid(match) ? Masker.maskAadhaar(match) : match
        );
        current = replaceMatches(
            current,
            PERSONAL_PAN,
            match -> {
                String upper = match.toUpperCase(Locale.ROOT);
                return panDetector.matchesFormat(upper) ? Masker.maskPan(upper) : match;
            }
        );
        current = replaceMatches(
            current,
            PERSONAL_EMAIL,
            match -> emailDetector.matchesFormat(match) ? Masker.maskEmail(match) : match
        );
        return replaceMatches(current, PERSONAL_PHONE, Masker::maskPhone);
    }

    private static String replaceMatches(String input, Pattern pattern, UnaryOperator<String> replacer) {
        Matcher matcher = pattern.matcher(input);
        StringBuilder sb = null;
        while (matcher.find()) {
            if (sb == null) {
                sb = new StringBuilder();
            }
            String replacement = replacer.apply(matcher.group());
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        if (sb == null) {
            return input;
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private GroupStats computeGroupStats(List<String> headers, List<List<String>> rows, List<String> cols) {
        if (rows.isEmpty()) {
            return new GroupStats(0, 0, List.of());
        }
        if (cols.isEmpty()) {
            List<Integer> sizes = new ArrayList<>(rows.size());
            for (int i = 0; i < rows.size(); i++) {
                sizes.add(rows.size());
            }
            return new GroupStats(rows.size() == 1 ? 1 : 0, rows.size(), sizes);
        }
        int[] idxs = new int[cols.size()];
        for (int i = 0; i < cols.size(); i++) {
            idxs[i] = headers.indexOf(cols.get(i));
        }

        Map<List<String>, Integer> counts = new HashMap<>();
        List<List<String>> rowTuples = new ArrayList<>(rows.size());
        for (List<String> r : rows) {
            List<String> tuple = new ArrayList<>(idxs.length);
            for (int idx : idxs) {
                tuple.add(idx >= 0 && idx < r.size() ? safe(r.get(idx)) : "");
            }
            rowTuples.add(tuple);
            counts.merge(tuple, 1, Integer::sum);
        }

        int unique = 0;
        int minK = Integer.MAX_VALUE;
        List<Integer> rowSizes = new ArrayList<>(rows.size());
        for (List<String> t : rowTuples) {
            int sz = counts.get(t);
            rowSizes.add(sz);
            if (sz == 1) unique++;
            if (sz < minK) minK = sz;
        }
        if (minK == Integer.MAX_VALUE) minK = 0;
        return new GroupStats(unique, minK, rowSizes);
    }

    public static boolean isBlockingIdentifier(V1DetectionEngine.Finding f) {
        if (f == null || !f.flagged()) {
            return false;
        }
        return !("name".equals(f.label()) && "low".equals(f.confidence()));
    }

    private boolean isNumericColumn(V1LinkageAndRiskEngine.TableSpec table, String col) {
        int idx = table.headers().indexOf(col);
        if (idx < 0) return false;
        int checked = 0;
        int numeric = 0;
        for (List<String> r : table.rows()) {
            String v = idx < r.size() ? safe(r.get(idx)) : "";
            if (v.isEmpty()) continue;
            checked++;
            try {
                new BigDecimal(v);
                numeric++;
            } catch (Exception ignored) {}
            if (checked >= 30) break;
        }
        return checked > 0 && numeric == checked;
    }

    private boolean isDateColumn(String col) {
        String l = col.toLowerCase(Locale.ROOT);
        return l.contains("date") || l.equals("dob");
    }

    private int defaultNumericBand(String col) {
        String l = col == null ? "" : col.toLowerCase(Locale.ROOT);
        if (l.contains("salary") || l.contains("ctc")) {
            return 200000;
        }
        if (l.equals("age") || l.equals("tenure_years")) {
            return 10;
        }
        if (l.equals("join_year")) {
            return 5;
        }
        return 20000;
    }

    private String safe(String v) {
        return v == null ? "" : v.trim();
    }

    private record GroupStats(int uniqueRows, int minK, List<Integer> rowGroupSizes) {}
}
