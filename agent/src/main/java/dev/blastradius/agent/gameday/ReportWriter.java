package dev.blastradius.agent.gameday;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import dev.blastradius.agent.AgentProperties;
import dev.blastradius.agent.gameday.Models.FixStep;
import dev.blastradius.agent.timeline.Timeline;
import tools.jackson.databind.JsonNode;

/** Writes the GameDay report as Markdown: facts from the run, plus the model's short summary. */
@Component
public class ReportWriter {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm").withZone(ZoneId.systemDefault());
    private static final Pattern SAFE_NAME = Pattern.compile("^[a-z0-9-]+\\.md$");

    private final Path dir;
    private final Timeline timeline;

    public ReportWriter(AgentProperties props, Timeline timeline) {
        this.dir = Path.of(props.reportsDir()).toAbsolutePath().normalize();
        this.timeline = timeline;
    }

    String write(GameDayRecord r, String summary) {
        String slug = r.plan != null ? r.plan.faultType() + "-" + r.plan.target() : "investigation";
        String name = STAMP.format(r.startedAt) + "-" + slug.replaceAll("[^a-z0-9-]", "-") + ".md";
        StringBuilder md = new StringBuilder();
        md.append("# GameDay report: ").append(r.goal).append("\n\n");
        md.append("*").append(r.startedAt).append(" · mode: ").append(r.mode).append(" · outcome: ").append(r.outcome).append("*\n\n");
        md.append("## Summary\n\n").append(summary == null ? "" : summary.trim()).append("\n\n");
        if (r.plan != null) {
            md.append("## Experiment\n\n").append(GameDayService.describe(r.plan)).append("\n\n");
            md.append("Success criteria: ").append(r.plan.successCriteria()).append("\n\n");
        }
        md.append("## Customer impact\n\n| Moment | Error rate | p95 latency | Throughput |\n|---|---|---|---|\n");
        row(md, "Before", r.baseline);
        row(md, "During the fault", r.during);
        row(md, "After the fix", r.verified);
        row(md, "After clean-up", r.after);
        if (r.faultEnd != null) {
            md.append("\nThe fault ended before clean-up: ").append(r.faultEnd).append(".\n");
        }
        if (r.diagnosis != null) {
            md.append("\n## Diagnosis\n\n**Category:** `").append(r.diagnosis.category()).append("` (confidence ")
                    .append(r.diagnosis.confidence()).append(")\n\n**Root cause:** ").append(r.diagnosis.rootCause())
                    .append("\n\n**Customer impact:** ").append(r.diagnosis.customerImpact()).append("\n\n**Evidence:**\n\n");
            for (String e : r.diagnosis.evidence()) {
                md.append("- ").append(e).append("\n");
            }
            md.append("\n## Fix\n\n");
            if (r.diagnosis.fix().isEmpty()) {
                md.append("No configuration change proposed.\n");
            }
            for (FixStep s : r.diagnosis.fix()) {
                md.append("- `").append(s.key()).append(" = ").append(s.value()).append("`: ").append(s.reason()).append("\n");
            }
            if (!r.appliedFixes.isEmpty()) {
                md.append("\nChanges applied (after approval), in order:\n\n");
                for (FixStep s : r.appliedFixes) {
                    md.append("1. `").append(s.key()).append(" = ").append(s.value()).append("`\n");
                }
            }
            md.append("\nApplied: ").append(r.fixApplied ? "yes" : "no");
            if (r.fixApplied) {
                md.append(". Verified under the fault: ").append(r.fixWorked ? "**impact contained**" : "**not contained**");
                if (r.fixWorked && r.pendingShare > 0.5) {
                    md.append(", in degraded mode: ").append(Math.round(r.pendingShare * 100))
                            .append("% of orders were accepted as pending and not charged yet");
                }
            }
            md.append("\n");
        }
        md.append("\n## Runbooks\n\n");
        if (!r.useRunbooks) {
            md.append("Off for this run (baseline without the knowledge base).\n");
        } else if (r.runbooks.isEmpty()) {
            md.append("None retrieved.\n");
        } else {
            List<String> cited = r.diagnosis == null || r.diagnosis.citations() == null ? List.of() : r.diagnosis.citations();
            md.append("| Excerpt | Score | Cited |\n|---|---|---|\n");
            for (var h : r.runbooks) {
                md.append("| `").append(h.id()).append("` | ").append(h.vectorRank() == null && h.keywordRank() == null ? "added (fix section)" : h.score()).append(" | ").append(cited.contains(h.id()) ? "yes" : "").append(" |\n");
            }
        }
        md.append("\n## Model usage\n\n").append(r.usage.summary()).append("\n\n| Step | Prompt tokens | Completion tokens | Time |\n|---|---|---|---|\n");
        for (ModelUsage.Call c : r.usage.calls()) {
            md.append("| ").append(c.step()).append(" | ").append(c.promptTokens()).append(" | ").append(c.completionTokens())
                    .append(" | ").append(String.format("%.1f s", c.millis() / 1000.0)).append(" |\n");
        }
        md.append("\n## Timeline\n\n| Time | Event | Detail |\n|---|---|---|\n");
        for (Timeline.Event e : timeline.snapshot()) {
            md.append("| ").append(e.at().toString(), 11, 19).append(" | ").append(e.kind()).append(": ").append(cell(e.title()))
                    .append(" | ").append(cell(e.text())).append(" |\n");
        }
        try {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(name), md.toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return name;
    }

    public List<String> list() {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString()).filter(n -> SAFE_NAME.matcher(n).matches()).sorted().toList().reversed();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Reads a report by name. Names are validated so a request can't reach outside the reports folder. */
    public String read(String name) {
        if (!SAFE_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("invalid report name");
        }
        Path p = dir.resolve(name).normalize();
        if (!p.startsWith(dir) || !Files.isRegularFile(p)) {
            throw new IllegalArgumentException("no such report");
        }
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void row(StringBuilder md, String label, JsonNode s) {
        if (s == null) {
            return;
        }
        md.append("| ").append(label).append(" | ").append(GameDayService.pct(s.path("error_rate").asDouble())).append(" | ")
                .append(s.path("p95_latency_ms").asLong()).append(" ms | ").append(s.path("throughput_rps").asDouble()).append(" req/s |\n");
    }

    private static String cell(String s) {
        if (s == null) {
            return "";
        }
        String flat = s.replace("|", "\\|").replace("\n", " ");
        return flat.length() > 160 ? flat.substring(0, 160) + " …" : flat;
    }
}
