package dev.blastradius.agent.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Splits a Markdown document into one chunk per "## " section. Each chunk carries the
 * document title, so a section read on its own still says which runbook or incident it is from.
 */
public final class MarkdownChunker {

    /** @param id stable citation id, "source#section-slug" */
    public record Chunk(String id, String source, String kind, String title, String heading, String text) {
    }

    private MarkdownChunker() {
    }

    public static List<Chunk> chunk(String source, String markdown) {
        String kind = source.startsWith("incidents/") ? "incident" : "runbook";
        String title = source;
        List<Chunk> chunks = new ArrayList<>();
        String heading = null;
        StringBuilder body = new StringBuilder();
        for (String line : markdown.split("\n", -1)) {
            if (line.startsWith("# ")) {
                title = line.substring(2).strip();
            } else if (line.startsWith("## ")) {
                add(chunks, source, kind, title, heading, body);
                heading = line.substring(3).strip();
                body.setLength(0);
            } else {
                body.append(line).append('\n');
            }
        }
        add(chunks, source, kind, title, heading, body);
        return chunks;
    }

    private static void add(List<Chunk> chunks, String source, String kind, String title, String heading, StringBuilder body) {
        String text = body.toString().strip();
        if (text.isEmpty()) {
            return;
        }
        String section = heading == null ? "overview" : heading;
        String id = source + "#" + slug(section);
        chunks.add(new Chunk(id, source, kind, title, section, title + " — " + section + "\n\n" + text));
    }

    static String slug(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    }
}
