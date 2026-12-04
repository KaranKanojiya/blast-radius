package dev.blastradius.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("blast-radius.agent")
public record AgentProperties(
        @DefaultValue("http://localhost:8090") String controlUrl,
        @DefaultValue("30") int observeSeconds,
        @DefaultValue("30") int verifySeconds,
        @DefaultValue("8") int maxToolCalls,
        @DefaultValue("10") int approvalTimeoutMinutes,
        @DefaultValue("reports") String reportsDir,
        @DefaultValue("knowledge") String knowledgeDir,
        @DefaultValue("4") int ragTopK,
        @DefaultValue("0.25") double ragKeywordWeight) {
}
