package org.fluxgate.studio.mcp;

import java.time.Clock;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/** Read only MCP server in front of the FluxGate Studio Admin API. */
@SpringBootApplication
@EnableConfigurationProperties(StudioMcpProperties.class)
public class StudioMcpApplication {

  public static void main(String[] args) {
    SpringApplication.run(StudioMcpApplication.class, args);
  }

  /** One clock for everything that compares times, so that tests can reason about them. */
  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
