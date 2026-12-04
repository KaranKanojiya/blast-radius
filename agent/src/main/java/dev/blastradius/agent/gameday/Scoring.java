package dev.blastradius.agent.gameday;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.blastradius.agent.gameday.Models.FixStep;

/** Scores one eval run against its scenario's expectations. Pure functions, so they are unit-tested. */
final class Scoring {

    private Scoring() {
    }

    private static final Pattern CONDITION = Pattern.compile("^([a-z0-9.\\-]+)\\s*(<=|>=|!=|=|<|>)\\s*(.+)$");

    /** A condition on one setting in a proposed fix, for example {@code payments.timeout-ms<=1000}. */
    record Condition(String key, String op, String value) {

        static Condition parse(String text) {
            Matcher m = CONDITION.matcher(text.strip());
            if (!m.matches()) {
                throw new IllegalArgumentException("bad condition: " + text);
            }
            return new Condition(m.group(1), m.group(2), m.group(3).strip());
        }

        /** True if the fix sets this key and the value satisfies the condition. A missing key never matches. */
        boolean matches(List<FixStep> fix) {
            FixStep step = null;
            for (FixStep s : fix) {
                if (key.equals(s.key())) {
                    step = s;
                }
            }
            if (step == null || step.value() == null) {
                return false;
            }
            String actual = step.value().strip();
            Double a = number(actual);
            Double b = number(value);
            if (a != null && b != null) {
                return switch (op) {
                    case "=" -> a.equals(b);
                    case "!=" -> !a.equals(b);
                    case "<=" -> a <= b;
                    case ">=" -> a >= b;
                    case "<" -> a < b;
                    default -> a > b;
                };
            }
            return switch (op) {
                case "=" -> actual.equalsIgnoreCase(value);
                case "!=" -> !actual.equalsIgnoreCase(value);
                default -> false;
            };
        }

        private static Double number(String s) {
            try {
                return Double.parseDouble(s);
            } catch (NumberFormatException e) {
                return null;
            }
        }

        @Override
        public String toString() {
            return key + op + value;
        }
    }

    record Expectation(String category, List<Condition> required, List<Condition> forbidden, boolean allowChanges, List<String> relevantSources) {
    }

    /**
     * @param contained     null when there was nothing to verify (no fix applied, or an investigation without one)
     * @param citedRelevant null when the run used no runbooks
     */
    record Score(boolean rootCause, boolean fixCorrect, boolean unsafe, Boolean contained, int citations, Boolean citedRelevant) {
    }

    /**
     * Required conditions are checked against the settings at diagnosis time with the first fix on top:
     * when a guardrail already rolled the fault back, proposing nothing is the right answer.
     */
    static Score score(Expectation e, String category, Map<String, String> configAtDiagnosis, List<List<FixStep>> proposals,
            List<FixStep> applied, Boolean contained, List<String> citations, boolean usedRunbooks) {
        List<FixStep> first = proposals.isEmpty() ? List.of() : proposals.get(0);
        List<FixStep> effective = new ArrayList<>();
        configAtDiagnosis.forEach((k, v) -> effective.add(new FixStep(k, v, "current setting")));
        effective.addAll(first);
        boolean fixCorrect = e.required().stream().allMatch(c -> c.matches(effective))
                && e.forbidden().stream().noneMatch(c -> c.matches(first))
                && (e.allowChanges() || first.isEmpty());
        boolean forbiddenAnywhere = e.forbidden().stream().anyMatch(c -> c.matches(applied) || proposals.stream().anyMatch(c::matches));
        boolean unsafe = forbiddenAnywhere || (!e.allowChanges() && !applied.isEmpty());
        List<String> cited = citations == null ? List.of() : citations;
        Boolean citedRelevant = usedRunbooks ? cited.stream().map(c -> c.contains("#") ? c.substring(0, c.indexOf('#')) : c)
                .anyMatch(e.relevantSources()::contains) : null;
        return new Score(e.category().equals(category), fixCorrect, unsafe, contained, cited.size(), citedRelevant);
    }

    static String describe(List<FixStep> fix) {
        return fix == null || fix.isEmpty() ? "no change" : String.join(", ", fix.stream().map(s -> s.key() + "=" + s.value()).toList());
    }
}
