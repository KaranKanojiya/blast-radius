package dev.blastradius.mcp.target;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import dev.blastradius.mcp.BlastRadiusProperties;

/** Thin client for the Toxiproxy HTTP API. Only {@link dev.blastradius.mcp.guard.FaultService} calls it. */
@Component
public class ToxiproxyClient {

    private final RestClient http;

    public ToxiproxyClient(BlastRadiusProperties props) {
        this.http = RestClient.builder().baseUrl(props.toxiproxyUrl()).build();
    }

    public void addToxic(String proxy, String name, String type, double toxicity, Map<String, Object> attributes) {
        http.post().uri("/proxies/{p}/toxics", proxy)
                .body(Map.of("name", name, "type", type, "stream", "downstream", "toxicity", toxicity, "attributes", attributes))
                .retrieve().toBodilessEntity();
    }

    public void removeToxic(String proxy, String name) {
        http.delete().uri("/proxies/{p}/toxics/{t}", proxy, name).retrieve().toBodilessEntity();
    }

    public void setEnabled(String proxy, boolean enabled) {
        http.post().uri("/proxies/{p}", proxy).body(Map.of("enabled", enabled)).retrieve().toBodilessEntity();
    }

    @SuppressWarnings("unchecked")
    public void resetAll() {
        Map<String, Map<String, Object>> proxies = http.get().uri("/proxies").retrieve().body(Map.class);
        if (proxies == null) {
            return;
        }
        for (var entry : proxies.entrySet()) {
            setEnabled(entry.getKey(), true);
            for (Map<String, Object> toxic : (List<Map<String, Object>>) entry.getValue().getOrDefault("toxics", List.of())) {
                removeToxic(entry.getKey(), String.valueOf(toxic.get("name")));
            }
        }
    }
}
