package dev.blastradius.mcp.guard;

/** A request the guardrails refuse. The message is returned to the model verbatim, so it says what is allowed. */
public class GuardrailViolation extends RuntimeException {

    public GuardrailViolation(String message) {
        super(message);
    }
}
