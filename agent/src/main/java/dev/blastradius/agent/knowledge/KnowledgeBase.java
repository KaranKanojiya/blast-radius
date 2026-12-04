package dev.blastradius.agent.knowledge;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import dev.blastradius.agent.AgentProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runbooks and past incidents, searchable two ways and fused:
 * <ul>
 *   <li><b>vector</b>: pgvector cosine similarity over nomic-embed-text embeddings (meaning)</li>
 *   <li><b>keyword</b>: Postgres full-text search over the same rows (exact terms such as
 *       {@code HikariPool} or {@code pricing-v2})</li>
 *   <li><b>hybrid</b>: reciprocal rank fusion of both lists</li>
 * </ul>
 * The corpus is re-embedded only when its content hash changes.
 */
@Component
public class KnowledgeBase {

    public record Hit(String id, String source, String heading, String text, double score, Integer vectorRank, Integer keywordRank) {
    }

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBase.class);
    private static final String TABLE = "kb_chunks";
    private static final int RRF_K = 60;
    private static final int CANDIDATES = 10;
    private static final Set<String> STOPWORDS = Set.of("the", "and", "for", "with", "that", "this", "are", "was", "but", "from", "what",
            "when", "should", "does", "have", "has", "into", "near", "all", "our", "you", "your", "not", "out", "rest", "every", "which",
            "about", "some", "than", "then", "they", "them", "there", "were", "will", "would", "could", "can", "its", "after", "before");

    private final VectorStore vectors;
    private final JdbcTemplate jdbc;
    private final Path dir;
    private final JsonMapper json = JsonMapper.builder().build();
    private final double keywordWeight;
    private volatile boolean ready;
    private volatile String status = "not ingested yet";

    public KnowledgeBase(VectorStore vectors, JdbcTemplate jdbc, AgentProperties props) {
        this.vectors = vectors;
        this.jdbc = jdbc;
        this.dir = Path.of(props.knowledgeDir()).toAbsolutePath().normalize();
        this.keywordWeight = props.ragKeywordWeight();
    }

    public boolean ready() {
        return ready;
    }

    public String status() {
        return status;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        try {
            ingestIfChanged(false);
        } catch (RuntimeException e) {
            status = "unavailable: " + e.getMessage();
            log.warn("knowledge base unavailable, GameDays will run without runbooks: {}", e.toString());
        }
    }

    /** Embeds and stores the corpus if it changed since the last ingestion (or always, when forced). */
    public synchronized String ingestIfChanged(boolean force) {
        List<MarkdownChunker.Chunk> chunks = load();
        String hash = hash(chunks);
        jdbc.execute("CREATE TABLE IF NOT EXISTS kb_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
        List<String> stored = jdbc.queryForList("SELECT value FROM kb_meta WHERE key = 'corpus_hash'", String.class);
        if (!force && !stored.isEmpty() && stored.get(0).equals(hash)) {
            ready = true;
            status = chunks.size() + " chunks, up to date";
            return status;
        }
        long start = System.currentTimeMillis();
        jdbc.execute("DELETE FROM " + TABLE);
        List<Document> docs = chunks.stream().map(c -> Document.builder()
                .id(UUID.nameUUIDFromBytes(c.id().getBytes(StandardCharsets.UTF_8)).toString())
                .text(c.text())
                .metadata(Map.of("chunk_id", c.id(), "source", c.source(), "kind", c.kind(), "heading", c.heading(), "title", c.title()))
                .build()).toList();
        vectors.add(docs);
        jdbc.execute("CREATE INDEX IF NOT EXISTS kb_chunks_fts ON " + TABLE + " USING gin (to_tsvector('english', content))");
        jdbc.update("INSERT INTO kb_meta (key, value) VALUES ('corpus_hash', ?) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value", hash);
        ready = true;
        status = chunks.size() + " chunks from " + chunks.stream().map(MarkdownChunker.Chunk::source).distinct().count()
                + " documents, embedded in " + (System.currentTimeMillis() - start) + " ms";
        log.info("knowledge base: {}", status);
        return status;
    }

    public List<Hit> search(String query, int k) {
        return hybrid(query, k);
    }

    public List<Hit> vector(String query, int k) {
        List<Document> docs = vectors.similaritySearch(SearchRequest.builder().query(query).topK(k).build());
        List<Hit> hits = new ArrayList<>();
        for (int i = 0; i < docs.size(); i++) {
            Document d = docs.get(i);
            Map<String, Object> m = d.getMetadata();
            hits.add(new Hit(String.valueOf(m.get("chunk_id")), String.valueOf(m.get("source")), String.valueOf(m.get("heading")),
                    d.getText(), d.getScore() == null ? 0 : d.getScore(), i + 1, null));
        }
        return hits;
    }

    public List<Hit> keyword(String query, int k) {
        String tsquery = tsquery(query);
        if (tsquery.isEmpty()) {
            return List.of();
        }
        List<Hit> hits = new ArrayList<>();
        jdbc.query("SELECT content, metadata::text AS md, ts_rank_cd(to_tsvector('english', content), to_tsquery('english', ?)) AS rank "
                + "FROM " + TABLE + " WHERE to_tsvector('english', content) @@ to_tsquery('english', ?) ORDER BY rank DESC LIMIT ?",
                rs -> {
                    JsonNode m = json.readTree(rs.getString("md"));
                    hits.add(new Hit(m.path("chunk_id").asString(), m.path("source").asString(), m.path("heading").asString(),
                            rs.getString("content"), rs.getDouble("rank"), null, hits.size() + 1));
                }, tsquery, tsquery, k);
        return hits;
    }

    /** Hybrid search with the configured keyword weight (chosen from the retrieval eval). */
    public List<Hit> hybrid(String query, int k) {
        return hybrid(query, k, keywordWeight);
    }

    /**
     * Weighted reciprocal rank fusion: score = 1/(60 + vector rank) + w/(60 + keyword rank).
     * Rank-based, so the two lists' different score scales don't matter.
     */
    public List<Hit> hybrid(String query, int k, double keywordWeight) {
        Map<String, Hit> byId = new LinkedHashMap<>();
        Map<String, Double> score = new LinkedHashMap<>();
        Map<String, Integer> vRank = new LinkedHashMap<>();
        Map<String, Integer> kRank = new LinkedHashMap<>();
        for (Hit h : vector(query, CANDIDATES)) {
            byId.putIfAbsent(h.id(), h);
            vRank.put(h.id(), h.vectorRank());
            score.merge(h.id(), 1.0 / (RRF_K + h.vectorRank()), Double::sum);
        }
        for (Hit h : keyword(query, CANDIDATES)) {
            byId.putIfAbsent(h.id(), h);
            kRank.put(h.id(), h.keywordRank());
            score.merge(h.id(), keywordWeight / (RRF_K + h.keywordRank()), Double::sum);
        }
        return score.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(k).map(e -> {
            Hit h = byId.get(e.getKey());
            return new Hit(h.id(), h.source(), h.heading(), h.text(), Math.round(e.getValue() * 10000) / 10000.0,
                    vRank.get(h.id()), kRank.get(h.id()));
        }).toList();
    }

    /**
     * Adds the "Fix" section of the top {@code maxRunbooks} runbooks among the hits, when it was not
     * retrieved itself. Symptom sections match incident evidence best, but the remedy lives in its
     * own section; without it the model fills the gap with a generic fix.
     */
    public List<Hit> withFixSections(List<Hit> hits, int maxRunbooks) {
        List<Hit> out = new ArrayList<>(hits);
        Set<String> present = new java.util.HashSet<>(hits.stream().map(Hit::id).toList());
        List<String> runbooks = hits.stream().map(Hit::source).filter(s -> s.startsWith("runbooks/")).distinct().limit(maxRunbooks).toList();
        for (String source : runbooks) {
            String id = source + "#fix";
            if (present.contains(id)) {
                continue;
            }
            jdbc.query("SELECT content FROM " + TABLE + " WHERE metadata->>'chunk_id' = ?",
                    rs -> {
                        out.add(new Hit(id, source, "Fix", rs.getString("content"), 0, null, null));
                    }, id);
        }
        return out;
    }

    /** OR of the query's meaningful words, restricted to [a-z0-9] so user text can never form tsquery syntax. */
    static String tsquery(String query) {
        Set<String> words = new java.util.LinkedHashSet<>();
        for (String w : query.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (w.length() >= 3 && !STOPWORDS.contains(w)) {
                words.add(w);
            }
        }
        return String.join(" | ", words.stream().limit(40).toList());
    }

    private List<MarkdownChunker.Chunk> load() {
        if (!Files.isDirectory(dir)) {
            throw new IllegalStateException("knowledge folder not found: " + dir);
        }
        List<MarkdownChunker.Chunk> chunks = new ArrayList<>();
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".md")).sorted().toList()) {
                String source = dir.relativize(p).toString().replace('\\', '/');
                chunks.addAll(MarkdownChunker.chunk(source, Files.readString(p)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return chunks;
    }

    private static String hash(List<MarkdownChunker.Chunk> chunks) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (MarkdownChunker.Chunk c : chunks) {
                sha.update(c.id().getBytes(StandardCharsets.UTF_8));
                sha.update(c.text().getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    Path dir() {
        return dir;
    }
}
