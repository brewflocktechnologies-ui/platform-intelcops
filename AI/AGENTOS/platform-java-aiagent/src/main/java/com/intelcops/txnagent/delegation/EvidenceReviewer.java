package com.intelcops.txnagent.delegation;

import com.intelcops.txnagent.workflows.Dto.Report;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The Evidence Review specialist: a deterministic check that every transaction id, event id and monetary amount in
 * the model's report actually appears in the evidence gathered by tools. Anything else is labelled unverified.
 * This is the output guardrail; it does not depend on the model grading itself.
 */
public final class EvidenceReviewer {
    private static final Pattern TXN = Pattern.compile("TXN-\\d{4}-\\d{6}");
    private static final Pattern EVT = Pattern.compile("EVT-\\d+");
    private static final Pattern AMOUNT = Pattern.compile("(?<![\\w.-])\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?|(?<![\\w.-])\\d+\\.\\d{2}(?![\\w])");

    private EvidenceReviewer() {}

    public record Review(Report report, List<String> unverified, double groundedness) {}

    public static Review review(Report r, String evidence, String question) {
        String allowed = evidence + "\n" + question;
        Set<BigDecimal> evidenceAmounts = new HashSet<>();
        Matcher em = AMOUNT.matcher(allowed);
        while (em.find()) evidenceAmounts.add(number(em.group()));

        String text = String.join("\n", Stream.of(List.of(nz(r.summary())), nn(r.confirmedFacts()), nn(r.evidenceRefs()), nn(r.transactionRefs()))
                .flatMap(List::stream).toList());
        List<String> unverified = new ArrayList<>();
        int claims = 0;
        for (Pattern p : List.of(TXN, EVT)) {
            Matcher m = p.matcher(text);
            Set<String> seen = new HashSet<>();
            while (m.find()) if (seen.add(m.group())) { claims++; if (!allowed.contains(m.group())) unverified.add(m.group()); }
        }
        Matcher m = AMOUNT.matcher(text);
        Set<BigDecimal> seen = new HashSet<>();
        while (m.find()) {
            BigDecimal v = number(m.group());
            if (seen.add(v)) { claims++; if (!evidenceAmounts.contains(v)) unverified.add("amount " + m.group()); }
        }
        List<String> warnings = new ArrayList<>(nn(r.warnings()));
        List<String> unknowns = new ArrayList<>(nn(r.unknowns()));
        if (!unverified.isEmpty()) {
            warnings.add("UNVERIFIED_CLAIMS");
            unknowns.add("Not supported by retrieved evidence (treat as unverified): " + String.join(", ", unverified));
        }
        if (nn(r.confirmedFacts()).isEmpty() && !warnings.contains("UNSTRUCTURED_ANSWER")) warnings.add("NO_CONFIRMED_FACTS");
        Report reviewed = new Report(nz(r.summary()), nn(r.confirmedFacts()), nn(r.hypotheses()), unknowns, nn(r.recommendations()),
                nn(r.evidenceRefs()), nn(r.transactionRefs()), warnings);
        return new Review(reviewed, unverified, claims == 0 ? 1.0 : (claims - unverified.size()) / (double) claims);
    }

    private static BigDecimal number(String s) { return new BigDecimal(s.replace(",", "")).stripTrailingZeros(); }

    private static String nz(String s) { return s == null ? "" : s; }

    private static List<String> nn(List<String> l) { return l == null ? List.of() : l; }
}
