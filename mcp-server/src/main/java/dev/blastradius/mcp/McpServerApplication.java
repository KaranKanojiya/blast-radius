package dev.blastradius.mcp;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import dev.blastradius.mcp.tools.GameDayTools;

/**
 * The Blast Radius MCP server. It is the only component allowed to touch the target system,
 * and it enforces the GameDay guardrails no matter what a model asks for.
 */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(BlastRadiusProperties.class)
public class McpServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(McpServerApplication.class, args);
    }

    @Bean
    ToolCallbackProvider gameDayToolCallbacks(GameDayTools tools) {
        return MethodToolCallbackProvider.builder().toolObjects(tools).build();
    }
}
