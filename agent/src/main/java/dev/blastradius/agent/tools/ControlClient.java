package dev.blastradius.agent.tools;

import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import dev.blastradius.agent.AgentProperties;

/** The MCP server's operator API: live numbers, kill switch and reset. Used by the UI, never by the model. */
@Component
public class ControlClient {

    private final RestClient http;

    public ControlClient(AgentProperties props) {
        this.http = RestClient.builder().baseUrl(props.controlUrl()).build();
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> live() {
        return http.get().uri("/api/live").retrieve().body(Map.class);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> stop() {
        return http.post().uri("/api/stop").retrieve().body(Map.class);
    }

    /** Red-herring setup: turn the noisy background job on or off (operator API, never a model tool). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> noise(boolean enabled) {
        return http.post().uri("/api/noise").body(Map.of("enabled", enabled)).retrieve().body(Map.class);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> reset() {
        return http.post().uri("/api/reset").retrieve().body(Map.class);
    }
}
