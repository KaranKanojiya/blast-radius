package dev.blastradius.agent.timeline;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;

import dev.blastradius.agent.AgentProperties;

/**
 * Blocks a GameDay step until a human approves or declines it in the web UI. No answer
 * within the timeout counts as "declined": the safe default is to change nothing.
 */
@Component
public class ApprovalGate {

    private final Timeline timeline;
    private final long timeoutMinutes;
    private final Map<String, CompletableFuture<Boolean>> pending = new ConcurrentHashMap<>();
    private final AtomicInteger seq = new AtomicInteger();
    private volatile boolean autoApprove;

    /** Eval runs only: approvals are granted without a human and marked as such on the timeline. */
    public void setAutoApprove(boolean autoApprove) {
        this.autoApprove = autoApprove;
    }

    public ApprovalGate(Timeline timeline, AgentProperties props) {
        this.timeline = timeline;
        this.timeoutMinutes = props.approvalTimeoutMinutes();
    }

    public boolean request(String title, String text, Object details) {
        String id = "A-" + seq.incrementAndGet();
        if (autoApprove) {
            timeline.emit("approval", title, text, Map.of("approvalId", id, "details", details, "auto", true));
            timeline.emit("decision", "Auto-approved (eval run)", "Granted automatically; guardrails still apply.", Map.of("approvalId", id, "approved", true));
            return true;
        }
        CompletableFuture<Boolean> decision = new CompletableFuture<>();
        pending.put(id, decision);
        timeline.emit("approval", title, text, Map.of("approvalId", id, "details", details));
        boolean approved;
        try {
            approved = decision.get(timeoutMinutes, TimeUnit.MINUTES);
        } catch (TimeoutException e) {
            approved = false;
            timeline.emit("decision", "No answer: treated as declined", "Nothing was changed.", Map.of("approvalId", id, "approved", false));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            approved = false;
        } catch (ExecutionException e) {
            approved = false;
        } finally {
            pending.remove(id);
        }
        return approved;
    }

    public boolean decide(String id, boolean approved) {
        CompletableFuture<Boolean> decision = pending.get(id);
        if (decision == null) {
            return false;
        }
        timeline.emit("decision", approved ? "Approved" : "Declined", approved ? "Going ahead." : "Nothing will be changed.",
                Map.of("approvalId", id, "approved", approved));
        return decision.complete(approved);
    }

    public void cancelAll() {
        pending.values().forEach(f -> f.complete(false));
    }
}
