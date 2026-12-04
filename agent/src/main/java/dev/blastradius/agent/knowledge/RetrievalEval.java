package dev.blastradius.agent.knowledge;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Measures retrieval quality on knowledge/eval/retrieval-queries.yaml: recall@k at the
 * document level (a relevant document counts as found if any of its chunks is in the top k)
 * and mean reciprocal rank, for vector-only, keyword-only and hybrid search.
 */
@Component
public class RetrievalEval {

    /** hitAt1: share of queries whose top result is relevant. recallAtK: share of relevant documents found in the top k. */
    public record Row(String method, double hitAt1, double recallAt3, double recallAt5, double mrr) {
    }

    public record QueryResult(String query, List<String> relevant, Map<String, List<String>> top5BySource) {
    }

    public record Report(int queries, List<Row> rows, List<QueryResult> details) {
    }

    private final KnowledgeBase kb;

    public RetrievalEval(KnowledgeBase kb) {
        this.kb = kb;
    }

    @SuppressWarnings("unchecked")
    public Report run() {
        Map<String, Object> spec;
        try {
            spec = new Yaml(new SafeConstructor(new LoaderOptions()))
                    .load(Files.readString(kb.dir().resolve("eval/retrieval-queries.yaml")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Map<String, Object>> queries = (List<Map<String, Object>>) spec.get("queries");
        Map<String, BiFunction<String, Integer, List<KnowledgeBase.Hit>>> methods = new LinkedHashMap<>();
        methods.put("vector", kb::vector);
        methods.put("keyword", kb::keyword);
        methods.put("hybrid w=1.0", (q, k) -> kb.hybrid(q, k, 1.0));
        methods.put("hybrid w=0.5", (q, k) -> kb.hybrid(q, k, 0.5));
        methods.put("hybrid w=0.25", (q, k) -> kb.hybrid(q, k, 0.25));

        List<Row> rows = new ArrayList<>();
        Map<String, Map<String, List<String>>> details = new LinkedHashMap<>();
        for (var method : methods.entrySet()) {
            double r1 = 0, r3 = 0, r5 = 0, mrr = 0;
            for (Map<String, Object> q : queries) {
                String query = (String) q.get("query");
                List<String> relevant = (List<String>) q.get("relevant");
                List<String> ranked = sources(method.getValue().apply(query, 10));
                r1 += !ranked.isEmpty() && relevant.contains(ranked.get(0)) ? 1 : 0;
                r3 += recall(relevant, ranked, 3);
                r5 += recall(relevant, ranked, 5);
                mrr += reciprocalRank(relevant, ranked);
                details.computeIfAbsent(query, x -> new LinkedHashMap<>()).put(method.getKey(), ranked.stream().limit(5).toList());
            }
            int n = queries.size();
            rows.add(new Row(method.getKey(), round(r1 / n), round(r3 / n), round(r5 / n), round(mrr / n)));
        }
        List<QueryResult> results = new ArrayList<>();
        for (Map<String, Object> q : queries) {
            results.add(new QueryResult((String) q.get("query"), (List<String>) q.get("relevant"), details.get(q.get("query"))));
        }
        return new Report(queries.size(), rows, results);
    }

    /** Distinct source documents in rank order. */
    static List<String> sources(List<KnowledgeBase.Hit> hits) {
        Set<String> seen = new LinkedHashSet<>();
        hits.forEach(h -> seen.add(h.source()));
        return List.copyOf(seen);
    }

    static double recall(List<String> relevant, List<String> ranked, int k) {
        long found = relevant.stream().filter(r -> ranked.stream().limit(k).anyMatch(r::equals)).count();
        return (double) found / relevant.size();
    }

    static double reciprocalRank(List<String> relevant, List<String> ranked) {
        for (int i = 0; i < ranked.size(); i++) {
            if (relevant.contains(ranked.get(i))) {
                return 1.0 / (i + 1);
            }
        }
        return 0;
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
