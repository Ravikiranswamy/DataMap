package com.datamap.engine.v1;

import com.datamap.engine.checksum.VerhoeffChecksum;
import com.datamap.engine.detector.AadhaarDetector;
import com.datamap.engine.detector.EmailDetector;
import com.datamap.engine.detector.PanDetector;
import com.datamap.engine.detector.PhoneDetector;
import com.datamap.engine.enums.IdentifierType;
import com.datamap.engine.header.HeaderMatcher;
import com.datamap.engine.masker.Masker;
import com.datamap.engine.model.DetectionResult;
import com.datamap.engine.model.HeaderMatchResult;
import com.datamap.engine.scoring.Sampler;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java v1 detection engine producing one finding per column, including
 * cleared look-alike traps, hidden clues (USN, PAN, scheme), and free-text hit counts.
 */
public class V1DetectionEngine {

    private static final Pattern USN_PATTERN = Pattern.compile("^1[A-Z]{2}\\d{2}[A-Z]{2}\\d{3}$");
    private static final Pattern EMP_ID_PATTERN = Pattern.compile("^(?:EMP|STF|STAFF|WRK)[-_]?\\d{3,8}$", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMPACT_ID_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{2,20}$");
    private static final Pattern IFSC_PATTERN = Pattern.compile("^[A-Z]{4}0[A-Z0-9]{6}$");
    private static final Pattern BANK_ACCOUNT_PATTERN = Pattern.compile("^\\d{9,18}$");
    private static final Pattern TWELVE_DIGITS = Pattern.compile("^\\d{12}$");
    private static final Pattern TEN_DIGITS = Pattern.compile("^\\d{10}$");
    private static final Pattern EMBEDDED_PHONE = Pattern.compile("(?<!\\d)[6-9]\\d{9}(?!\\d)");
    private static final Pattern EMBEDDED_EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern EMBEDDED_AADHAAR = Pattern.compile("(?<!\\d)[2-9]\\d{3}(?:[\\s-]?\\d{4}){2}(?!\\d)");
    private static final Pattern EMBEDDED_PAN = Pattern.compile("\\b[A-Za-z]{5}\\d{4}[A-Za-z]\\b");
    private static final Pattern SOCIAL_CATEGORY_SCHEME = Pattern.compile(
        "\\b(sc|st|obc|sc/st|minority|ebc|bc|post-matric|caste|tribal)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern HR_SENSITIVE_BENEFIT = Pattern.compile(
        "\\b(sc|st|obc|sc/st|minority|ebc|bc|caste|tribal|maternity|disability|pwd|medical|chronic|health|psychiatric)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private final AadhaarDetector aadhaarDetector = new AadhaarDetector();
    private final PanDetector panDetector = new PanDetector();
    private final PhoneDetector phoneDetector = new PhoneDetector();
    private final EmailDetector emailDetector = new EmailDetector();
    private final HeaderMatcher headerMatcher = new HeaderMatcher();
    private final Sampler sampler = new Sampler();

    public record Clue(String type, List<String> reveals, String detail) {}

    public record Finding(
        String fileId,
        String column,
        int ordinal,
        boolean flagged,
        String label,
        String confidence,
        List<String> reasons,
        String explanation,
        List<Clue> clues,
        Map<String, Integer> hitCounts,
        String maskedSample
    ) {}

    public record TableInput(String fileId, List<String> headers, List<List<String>> rows) {}

    public record ScanOutput(
        int columnsScanned,
        int identifierColumns,
        int lowConfidenceColumns,
        int hiddenClues,
        List<Finding> findings
    ) {}

    public ScanOutput scanAll(List<TableInput> tables) {
        List<Finding> allFindings = new ArrayList<>();
        int totalColumns = 0;
        int identifierCols = 0;
        int lowConfCols = 0;
        int hiddenClues = 0;

        for (TableInput table : tables) {
            List<String> headers = table.headers();
            List<List<String>> rows = table.rows();
            for (int colIdx = 0; colIdx < headers.size(); colIdx++) {
                totalColumns++;
                String colName = headers.get(colIdx);
                List<String> colValues = extractColumn(rows, colIdx);
                Finding finding = analyzeColumn(table.fileId(), colName, colIdx + 1, colValues);
                allFindings.add(finding);

                if (finding.flagged() && !isLowConfidenceNameOnly(finding)) {
                    identifierCols++;
                }
                if ("low".equals(finding.confidence())) {
                    lowConfCols++;
                }
                hiddenClues += finding.clues().size();
            }
        }

        return new ScanOutput(totalColumns, identifierCols, lowConfCols, hiddenClues, allFindings);
    }

    private boolean isLowConfidenceNameOnly(Finding f) {
        return "name".equals(f.label()) && "low".equals(f.confidence());
    }

    private List<String> extractColumn(List<List<String>> rows, int colIdx) {
        List<String> vals = new ArrayList<>(rows.size());
        for (List<String> row : rows) {
            vals.add(row != null && colIdx < row.size() ? row.get(colIdx) : null);
        }
        return vals;
    }

    private Finding analyzeColumn(String fileId, String column, int ordinal, List<String> colValues) {
        String normHeader = column == null ? "" : column.trim().toLowerCase(Locale.ROOT);
        List<String> nonEmpty = colValues.stream()
            .filter(v -> v != null && !v.isBlank())
            .map(String::trim)
            .toList();
        List<String> samples = sampler.sample(colValues);

        // 1. USN / Roll Number check
        if (!samples.isEmpty()) {
            long usnMatches = samples.stream().filter(s -> USN_PATTERN.matcher(s.toUpperCase(Locale.ROOT)).matches()).count();
            if ((double) usnMatches / samples.size() >= 0.7) {
                List<String> reasons = new ArrayList<>();
                if (normHeader.contains("usn") || normHeader.contains("roll")) {
                    reasons.add("header_hint");
                }
                reasons.add("roll_number_regex");
                return new Finding(
                    fileId, column, ordinal, true, "roll_number", "high",
                    reasons,
                    "Roll number format found. The number itself encodes branch and batch.",
                    List.of(new Clue(
                        "roll_number_encoding",
                        List.of("branch", "batch"),
                        "Branch code and joining year can be decoded."
                    )),
                    null,
                    maskRollNumber(samples.get(0))
                );
            }
        }

        // 1b. Employee / Staff ID (HR domains)
        if (!samples.isEmpty()) {
            boolean headerIsEmpId = isEmployeeIdHeader(normHeader);
            long empPatternHits = samples.stream()
                .filter(s -> EMP_ID_PATTERN.matcher(s).matches())
                .count();
            long compactIdHits = headerIsEmpId
                ? samples.stream().filter(s -> COMPACT_ID_PATTERN.matcher(s).matches()).count()
                : 0;
            if ((double) empPatternHits / samples.size() >= 0.7
                || (headerIsEmpId && (double) compactIdHits / samples.size() >= 0.7)) {
                List<String> reasons = new ArrayList<>();
                if (headerIsEmpId) {
                    reasons.add("header_hint");
                }
                reasons.add("employee_id_format");
                return new Finding(
                    fileId, column, ordinal, true, "employee_id",
                    headerIsEmpId ? "high" : "medium",
                    reasons,
                    "Employee or staff identifier format detected.",
                    List.of(), null, Masker.maskGeneric(samples.get(0))
                );
            }
        }

        // 1c. EPFO UAN (12-digit HR statutory number; check before 12-digit Verhoeff trap)
        if (!samples.isEmpty() && isUanHeader(normHeader) && isAllDigitsOfLength(samples, TWELVE_DIGITS)) {
            return new Finding(
                fileId, column, ordinal, true, "uan", "high",
                List.of("header_hint", "uan_format"),
                "Twelve-digit EPFO Universal Account Number (UAN) pattern detected.",
                List.of(), null, Masker.maskGeneric(samples.get(0))
            );
        }

        // 2. Aadhaar & 12-digit Verhoeff trap
        DetectionResult aadhaarRes = aadhaarDetector.evaluate(samples);
        HeaderMatchResult aadhaarHeader = headerMatcher.match(column, IdentifierType.AADHAAR);
        if (aadhaarRes.matchRate() >= 0.5) {
            double cRate = aadhaarRes.checksumRate() == null ? 0.0 : aadhaarRes.checksumRate();
            if (cRate >= 0.8) {
                String conf = aadhaarHeader.isMatch() ? "high" : "medium";
                List<String> reasons = new ArrayList<>();
                if (aadhaarHeader.isMatch()) {
                    reasons.add("header_hint");
                }
                reasons.add(String.format(Locale.ROOT, "valid_ratio_%.2f", aadhaarRes.matchRate()));
                reasons.add("verhoeff_pass");
                String masked = findFirstMasked(samples, aadhaarDetector, IdentifierType.AADHAAR);
                return new Finding(
                    fileId, column, ordinal, true, "aadhaar", conf,
                    reasons,
                    aadhaarHeader.isMatch()
                        ? "Header matches and sampled values pass the Aadhaar format and Verhoeff checksum."
                        : "Values pass the 12-digit Aadhaar format and Verhoeff checksum despite a neutral header.",
                    List.of(), null, masked
                );
            } else if (isAllDigitsOfLength(samples, TWELVE_DIGITS)) {
                return new Finding(
                    fileId, column, ordinal, false, "none", null,
                    List.of("verhoeff_fail"),
                    "Twelve digits, but the Verhoeff checksum fails, so it is not treated as an Aadhaar number.",
                    List.of(), null, null
                );
            }
        }

        // 3. PAN + structural clue
        DetectionResult panRes = panDetector.evaluate(samples);
        HeaderMatchResult panHeader = headerMatcher.match(column, IdentifierType.PAN);
        if (panRes.matchRate() >= 0.5) {
            String conf = (panHeader.isMatch() || panRes.matchRate() >= 0.8) ? "high" : "medium";
            List<String> reasons = new ArrayList<>();
            if (panHeader.isMatch()) {
                reasons.add("header_hint");
            }
            reasons.add(String.format(Locale.ROOT, "valid_ratio_%.2f", panRes.matchRate()));
            String masked = findFirstMasked(samples, panDetector, IdentifierType.PAN);
            return new Finding(
                fileId, column, ordinal, true, "pan", conf,
                reasons,
                "PAN format detected. The 4th and 5th characters reveal holder type and surname initial.",
                List.of(new Clue(
                    "pan_holder_and_initial",
                    List.of("holder_type", "surname_initial"),
                    "Fourth character indicates holder category and fifth indicates surname initial."
                )),
                null, masked
            );
        }

        // 3b. Indian Bank IFSC code
        if (!samples.isEmpty()) {
            long ifscHits = samples.stream()
                .filter(s -> IFSC_PATTERN.matcher(s.toUpperCase(Locale.ROOT)).matches())
                .count();
            double ifscRate = (double) ifscHits / samples.size();
            if (ifscRate >= 0.5) {
                boolean headerMatch = normHeader.contains("ifsc");
                String conf = (headerMatch || ifscRate >= 0.8) ? "high" : "medium";
                List<String> reasons = new ArrayList<>();
                if (headerMatch) {
                    reasons.add("header_hint");
                }
                reasons.add(String.format(Locale.ROOT, "valid_ratio_%.2f", ifscRate));
                return new Finding(
                    fileId, column, ordinal, true, "ifsc", conf,
                    reasons,
                    "Bank IFSC code detected, revealing bank and branch.",
                    List.of(new Clue(
                        "ifsc_bank_branch",
                        List.of("bank", "branch"),
                        "First 4 letters identify the bank and remaining characters identify the branch."
                    )),
                    null, Masker.maskGeneric(samples.get(0))
                );
            }
        }

        // 4. Phone & 10-digit non-mobile trap
        DetectionResult phoneRes = phoneDetector.evaluate(samples);
        HeaderMatchResult phoneHeader = headerMatcher.match(column, IdentifierType.PHONE);
        if (phoneRes.matchRate() >= 0.5) {
            String conf = (phoneHeader.isMatch() || phoneRes.matchRate() >= 0.8) ? "high" : "medium";
            List<String> reasons = new ArrayList<>();
            if (phoneHeader.isMatch()) {
                reasons.add("header_hint");
            }
            reasons.add(String.format(Locale.ROOT, "valid_ratio_%.2f", phoneRes.matchRate()));
            String masked = findFirstMasked(samples, phoneDetector, IdentifierType.PHONE);
            return new Finding(
                fileId, column, ordinal, true, "phone", conf,
                reasons,
                "10-digit Indian mobile number pattern detected.",
                List.of(), null, masked
            );
        } else if (!samples.isEmpty() && isAllDigitsOfLength(samples, TEN_DIGITS)) {
            return new Finding(
                fileId, column, ordinal, false, "none", null,
                List.of("phone_rule_not_met"),
                "Ten-digit number does not match Indian mobile prefix rules (6-9), so it is cleared.",
                List.of(), null, null
            );
        }

        // 5. Email
        DetectionResult emailRes = emailDetector.evaluate(samples);
        HeaderMatchResult emailHeader = headerMatcher.match(column, IdentifierType.EMAIL);
        if (emailRes.matchRate() >= 0.5) {
            String conf = (emailHeader.isMatch() || emailRes.matchRate() >= 0.8) ? "high" : "medium";
            List<String> reasons = new ArrayList<>();
            if (emailHeader.isMatch()) {
                reasons.add("header_hint");
            }
            reasons.add(String.format(Locale.ROOT, "valid_ratio_%.2f", emailRes.matchRate()));
            String masked = findFirstMasked(samples, emailDetector, IdentifierType.EMAIL);
            return new Finding(
                fileId, column, ordinal, true, "email", conf,
                reasons,
                "Personal email address pattern detected.",
                List.of(), null, masked
            );
        }

        // 5b. Bank Account Number (strictly header-guarded)
        if (!samples.isEmpty() && isBankAccountHeader(normHeader) && isAllDigitsOfLength(samples, BANK_ACCOUNT_PATTERN)) {
            return new Finding(
                fileId, column, ordinal, true, "bank_account", "high",
                List.of("header_hint", "bank_account_format"),
                "Bank account number pattern detected with matching account header.",
                List.of(), null, Masker.maskGeneric(samples.get(0))
            );
        }

        // 6. Free-text embedded PII scan across all rows (e.g., remarks)
        if (isFreeTextCandidate(normHeader, nonEmpty)) {
            PiiHits hits = scanEmbeddedPii(nonEmpty);
            if (hits.totalHits() > 0) {
                Map<String, Integer> hitCounts = new LinkedHashMap<>();
                hitCounts.put("phone", hits.phoneHits());
                hitCounts.put("email", hits.emailHits());
                if (hits.aadhaarHits() > 0) {
                    hitCounts.put("aadhaar", hits.aadhaarHits());
                }
                if (hits.panHits() > 0) {
                    hitCounts.put("pan", hits.panHits());
                }
                return new Finding(
                    fileId, column, ordinal, true, "free_text", "medium",
                    List.of("free_text_scan"),
                    "Free text contains embedded personal identifiers (phone, email, Aadhaar, or PAN).",
                    List.of(),
                    hitCounts,
                    null
                );
            }
        }

        // 7. Social-category / HR confidential clue on non-identifier column (e.g., scheme, benefit_plan)
        List<Clue> socialClues = new ArrayList<>();
        if (normHeader.contains("scheme") && nonEmpty.stream().anyMatch(v -> SOCIAL_CATEGORY_SCHEME.matcher(v).find())) {
            socialClues.add(new Clue(
                "implies_social_category",
                List.of("category"),
                "The scheme name implies a social category."
            ));
        } else if (normHeader.contains("benefit") && nonEmpty.stream().anyMatch(v -> HR_SENSITIVE_BENEFIT.matcher(v).find())) {
            socialClues.add(new Clue(
                "implies_sensitive_hr_attribute",
                List.of("health_or_category"),
                "Benefit plan names imply health, maternity, or social category attributes."
            ));
        }

        // 8. All-row outlier PII scan catches even a single misplaced identifier inside innocent columns (e.g., department)
        PiiHits outlierHits = scanEmbeddedPii(nonEmpty);
        if (outlierHits.totalHits() > 0) {
            return new Finding(
                fileId, column, ordinal, true, "outlier_pii", "medium",
                List.of("outlier_cell_pii"),
                "Isolated personal identifier value(s) detected inside isolated rows of this column.",
                socialClues,
                outlierHits.toNonZeroMap(),
                outlierHits.firstMaskedSample()
            );
        }

        if (!socialClues.isEmpty()) {
            boolean hrClue = socialClues.stream().anyMatch(c -> "implies_sensitive_hr_attribute".equals(c.type()));
            return new Finding(
                fileId, column, ordinal, false, "none", null,
                List.of(hrClue ? "sensitive_hr_clue" : "social_category_clue"),
                hrClue
                    ? "Benefit plan labels can reveal employee medical, maternity, or social category attributes."
                    : "Scheme names can imply a student's social category and require review before release.",
                socialClues,
                null, null
            );
        }

        // 9. Low-confidence name header hint
        if (normHeader.equals("name")
            || normHeader.equals("student_name")
            || normHeader.equals("full_name")
            || normHeader.equals("emp_name")
            || normHeader.equals("employee_name")
            || normHeader.equals("staff_name")) {
            String masked = nonEmpty.isEmpty() ? null : Masker.maskGeneric(nonEmpty.get(0));
            return new Finding(
                fileId, column, ordinal, true, "name", "low",
                List.of("header_hint"),
                "Column header suggests personal names.",
                List.of(), null, masked
            );
        }

        // 10. Clean / non-flagged column
        return new Finding(
            fileId, column, ordinal, false, "none", null,
            List.of(),
            "No direct identifier pattern detected.",
            List.of(), null, null
        );
    }

    private PiiHits scanEmbeddedPii(List<String> nonEmpty) {
        int phoneHits = 0;
        int emailHits = 0;
        int aadhaarHits = 0;
        int panHits = 0;
        String firstMasked = null;

        for (String val : nonEmpty) {
            Matcher am = EMBEDDED_AADHAAR.matcher(val);
            while (am.find()) {
                String cand = am.group();
                if (aadhaarDetector.isChecksumValid(cand)) {
                    aadhaarHits++;
                    if (firstMasked == null) {
                        firstMasked = Masker.maskAadhaar(cand);
                    }
                }
            }

            Matcher panm = EMBEDDED_PAN.matcher(val);
            while (panm.find()) {
                String cand = panm.group();
                if (panDetector.matchesFormat(cand)) {
                    panHits++;
                    if (firstMasked == null) {
                        firstMasked = Masker.maskPan(cand);
                    }
                }
            }

            Matcher pm = EMBEDDED_PHONE.matcher(val);
            while (pm.find()) {
                String cand = pm.group();
                phoneHits++;
                if (firstMasked == null) {
                    firstMasked = Masker.maskPhone(cand);
                }
            }

            Matcher em = EMBEDDED_EMAIL.matcher(val);
            while (em.find()) {
                String cand = em.group();
                if (emailDetector.matchesFormat(cand)) {
                    emailHits++;
                    if (firstMasked == null) {
                        firstMasked = Masker.maskEmail(cand);
                    }
                }
            }
        }
        return new PiiHits(phoneHits, emailHits, aadhaarHits, panHits, firstMasked);
    }

    private record PiiHits(
        int phoneHits,
        int emailHits,
        int aadhaarHits,
        int panHits,
        String firstMaskedSample
    ) {
        int totalHits() {
            return phoneHits + emailHits + aadhaarHits + panHits;
        }

        Map<String, Integer> toNonZeroMap() {
            Map<String, Integer> map = new LinkedHashMap<>();
            if (aadhaarHits > 0) map.put("aadhaar", aadhaarHits);
            if (panHits > 0) map.put("pan", panHits);
            if (phoneHits > 0) map.put("phone", phoneHits);
            if (emailHits > 0) map.put("email", emailHits);
            return map;
        }
    }

    private boolean isAllDigitsOfLength(List<String> samples, Pattern pattern) {
        if (samples.isEmpty()) {
            return false;
        }
        long hits = samples.stream()
            .filter(s -> pattern.matcher(s.replaceAll("[\\s-]", "")).matches())
            .count();
        return (double) hits / samples.size() >= 0.5;
    }

    private boolean isFreeTextCandidate(String normHeader, List<String> nonEmpty) {
        if (normHeader.contains("remark") || normHeader.contains("note") || normHeader.contains("comment")) {
            return true;
        }
        return nonEmpty.stream().anyMatch(v -> v.length() > 25 && v.contains(" "));
    }

    private String maskRollNumber(String sample) {
        if (sample == null || sample.length() < 4) {
            return "XXXX";
        }
        return sample.charAt(0) + "XX" + sample.substring(3, Math.min(5, sample.length())) + "XX...";
    }

    private boolean isEmployeeIdHeader(String normHeader) {
        return normHeader.equals("emp_id")
            || normHeader.equals("employee_id")
            || normHeader.equals("employee_code")
            || normHeader.equals("emp_code")
            || normHeader.equals("staff_id")
            || normHeader.equals("staff_code")
            || normHeader.equals("worker_id");
    }

    private boolean isUanHeader(String normHeader) {
        return normHeader.equals("uan")
            || normHeader.equals("uan_no")
            || normHeader.equals("uan_number")
            || normHeader.equals("pf_uan")
            || normHeader.equals("epfo_uan")
            || normHeader.equals("pf_no");
    }

    private boolean isBankAccountHeader(String normHeader) {
        return normHeader.equals("bank_account")
            || normHeader.equals("bank_account_no")
            || normHeader.equals("bank_acct")
            || normHeader.equals("account_no")
            || normHeader.equals("account_number")
            || normHeader.equals("acct_no")
            || normHeader.equals("salary_account");
    }

    private String findFirstMasked(
        List<String> samples,
        com.datamap.engine.detector.IdentifierDetector detector,
        IdentifierType type
    ) {
        for (String s : samples) {
            if (detector.matchesFormat(s)) {
                return Masker.mask(s, type);
            }
        }
        return null;
    }
}
