package org.fluxgate.studio.mcp.tool;

import java.time.Clock;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.ops.CallRateLimiter;
import org.fluxgate.studio.mcp.ops.ToolCallLog;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires the one runner that every server of this application uses, with its rate limit and its call
 * log. Tools are not listed here. A tool is served as soon as a bean of the type tool spec exists.
 */
@Configuration(proxyBeanMethods = false)
public class ToolConfiguration {

  @Bean
  CallRateLimiter callRateLimiter(StudioMcpProperties properties, Clock clock) {
    return new CallRateLimiter(properties.limits().callsPerMinute(), clock);
  }

  @Bean
  ToolCallLog toolCallLog() {
    return new ToolCallLog();
  }

  /** Payloads are built and written with the JSON mapper of the MCP server. */
  @Bean
  ToolRunner toolRunner(
      @Qualifier("mcpServerJsonMapper") JsonMapper mapper,
      StudioMcpProperties properties,
      CallRateLimiter limiter,
      ToolCallLog callLog) {
    return new ToolRunner(mapper, properties.limits().maxResultBytes(), limiter, callLog);
  }
}
