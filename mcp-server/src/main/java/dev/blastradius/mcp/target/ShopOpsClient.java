package dev.blastradius.mcp.target;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import dev.blastradius.mcp.BlastRadiusProperties;

/** Client for the shop services' /ops endpoints: logs, runtime config and change history. */
@Component
public class ShopOpsClient {

    private static final String ACTOR = "blast-radius";
    private final BlastRadiusProperties props;

    public ShopOpsClient(BlastRadiusProperties props) {
        this.props = props;
    }

    public List<Map<String, Object>> logs(String service, int sinceSeconds, String level, int limit) {
        return client(service).get()
                .uri(u -> u.path("/ops/logs").queryParam("sinceSeconds", sinceSeconds).queryParam("level", level).queryParam("limit", limit).build())
                .retrieve().body(listType());
    }

    public List<Map<String, Object>> changes(String service, int sinceMinutes) {
        return client(service).get().uri(u -> u.path("/ops/changes").queryParam("sinceMinutes", sinceMinutes).build())
                .retrieve().body(listType());
    }

    @SuppressWarnings("unchecked")
    public Map<String, String> config(String service) {
        return client(service).get().uri("/ops/config").retrieve().body(Map.class);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> setConfig(String service, String key, String value) {
        return client(service).post().uri("/ops/config").header("X-Actor", ACTOR)
                .body(Map.of("key", key, "value", value)).retrieve().body(Map.class);
    }

    public void reset(String service) {
        client(service).post().uri("/ops/reset").retrieve().toBodilessEntity();
    }

    public List<String> services() {
        return List.copyOf(props.services().keySet());
    }

    private RestClient client(String service) {
        String url = props.services().get(service);
        if (url == null) {
            throw new IllegalArgumentException("unknown service '" + service + "'; known: " + props.services().keySet());
        }
        return RestClient.builder().baseUrl(url).build();
    }

    @SuppressWarnings("unchecked")
    private static Class<List<Map<String, Object>>> listType() {
        return (Class<List<Map<String, Object>>>) (Class<?>) List.class;
    }
}
