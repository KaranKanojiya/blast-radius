package dev.blastradius.agent.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

class KnowledgeTest {

    @Test
    void chunksOnePerSectionWithTitleAndStableIds() {
        String md = "# Runbook: slow dependency\n\n## Symptoms\n\nSlow calls.\n\n## Fix\n\nShort timeout.\n";
        List<MarkdownChunker.Chunk> chunks = MarkdownChunker.chunk("runbooks/dependency-latency.md", md);
        assertThat(chunks).extracting(MarkdownChunker.Chunk::id)
                .containsExactly("runbooks/dependency-latency.md#symptoms", "runbooks/dependency-latency.md#fix");
        assertThat(chunks.get(1).text()).startsWith("Runbook: slow dependency — Fix").contains("Short timeout.");
        assertThat(chunks.get(0).kind()).isEqualTo("runbook");
        assertThat(MarkdownChunker.chunk("incidents/INC-1.md", "# I\n\nBody only.\n").get(0).id()).isEqualTo("incidents/INC-1.md#overview");
    }

    @Test
    void everyKnowledgeDocumentHasSectionsAndEveryEvalQueryPointsAtRealFiles() throws IOException {
        Path dir = Path.of("..", "knowledge");
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".md")).toList()) {
                assertThat(MarkdownChunker.chunk(dir.relativize(p).toString(), Files.readString(p))).as(p.toString()).hasSizeGreaterThan(1);
            }
        }
        for (String line : Files.readAllLines(dir.resolve("eval/retrieval-queries.yaml"))) {
            if (line.strip().startsWith("relevant:")) {
                for (String source : line.substring(line.indexOf('[') + 1, line.indexOf(']')).split(",")) {
                    assertThat(dir.resolve(source.strip())).as(source).exists();
                }
            }
        }
    }

    @Test
    void tsqueryKeepsOnlyPlainWordsSoUserTextCannotInjectSyntax() {
        assertThat(KnowledgeBase.tsquery("HikariPool: Connection is not available!")).isEqualTo("hikaripool | connection | available");
        assertThat(KnowledgeBase.tsquery("') | (drop & table:* !!")).isEqualTo("drop | table");
        assertThat(KnowledgeBase.tsquery("a an to")).isEmpty();
    }

    @Test
    void recallAndReciprocalRankAreComputedPerDocument() {
        List<String> ranked = List.of("runbooks/a.md", "incidents/b.md", "runbooks/c.md");
        assertThat(RetrievalEval.recall(List.of("runbooks/a.md", "runbooks/c.md"), ranked, 1)).isEqualTo(0.5);
        assertThat(RetrievalEval.recall(List.of("runbooks/a.md", "runbooks/c.md"), ranked, 3)).isEqualTo(1.0);
        assertThat(RetrievalEval.reciprocalRank(List.of("incidents/b.md"), ranked)).isEqualTo(0.5);
        assertThat(RetrievalEval.reciprocalRank(List.of("x.md"), ranked)).isZero();
    }
}
