package dev.blastradius.agent.gameday;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tokens and time spent on model calls in one run, per step, as reported by the model server. */
final class ModelUsage {

    record Call(String step, int promptTokens, int completionTokens, long millis) {
    }

    private final List<Call> calls = new ArrayList<>();

    synchronized void add(String step, Integer prompt, Integer completion, long millis) {
        calls.add(new Call(step, prompt == null ? 0 : prompt, completion == null ? 0 : completion, millis));
    }

    synchronized List<Call> calls() {
        return List.copyOf(calls);
    }

    synchronized int promptTokens() {
        return calls.stream().mapToInt(Call::promptTokens).sum();
    }

    synchronized int completionTokens() {
        return calls.stream().mapToInt(Call::completionTokens).sum();
    }

    synchronized long millis() {
        return calls.stream().mapToLong(Call::millis).sum();
    }

    String summary() {
        return String.format("%d model calls · %,d prompt + %,d completion = %,d tokens · %.0f s of model time",
                calls().size(), promptTokens(), completionTokens(), promptTokens() + completionTokens(), millis() / 1000.0);
    }

    Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("calls", calls().size());
        m.put("promptTokens", promptTokens());
        m.put("completionTokens", completionTokens());
        m.put("totalTokens", promptTokens() + completionTokens());
        m.put("modelSeconds", Math.round(millis() / 100.0) / 10.0);
        return m;
    }
}
