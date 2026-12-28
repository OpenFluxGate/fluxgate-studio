package org.fluxgate.studio.mcp.legacy;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.ServerHttpHeaderValidator;
import io.modelcontextprotocol.spec.McpSchema;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.context.CallContextExtractor;
import org.fluxgate.studio.mcp.ops.ToolCallLog;
import org.fluxgate.studio.mcp.tool.ToolRunner;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerModernProperties;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * Serves clients of older protocol revisions on the path of the server for the revision of 2026 07
 * 28. The starter wires one protocol generation per application, so the stateless server of the
 * protocol library for the older revisions is built here by hand. It has the name, the version and
 * the instructions of the other server, serves the same tool specs through the same runner, and its
 * transport uses the same header validator, the same context extractor and the same JSON mapper.
 * Both sit behind the same filters. Nothing of this package exists when the switch for older
 * clients is off.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(LegacyClientsCondition.class)
public class LegacyServerConfiguration {

  private static final Logger log = LoggerFactory.getLogger(LegacyServerConfiguration.class);

  @Bean
  LegacyHttpTransport legacyServerTransport(
      @Qualifier("mcpServerJsonMapper") JsonMapper mapper,
      @Qualifier("mcpHeaderValidator") ServerHttpHeaderValidator headerValidator,
      CallContextExtractor callContextExtractor,
      StudioMcpProperties properties,
      ToolCallLog callLog) {
    return new LegacyHttpTransport(
        mapper,
        headerValidator,
        callContextExtractor,
        properties.limits().maxRequestBytes(),
        callLog);
  }

  /**
   * The server offers tools and nothing else, and it never announces a change of the list. Its own
   * check of the arguments is switched off, which leaves the strict input schema in the list of
   * tools and hands every call to the runner. The runner answers a violation in the error shape of
   * this application. Handlers run on the thread of the request.
   */
  @Bean
  McpStatelessSyncServer legacyServer(
      LegacyHttpTransport legacyServerTransport,
      @Qualifier("mcpServerJsonMapper") JsonMapper mapper,
      McpServerProperties server,
      ObjectProvider<ToolSpec> specs,
      ToolRunner runner) {
    McpStatelessSyncServer built =
        McpServer.sync(legacyServerTransport)
            .serverInfo(server.getName(), server.getVersion())
            .instructions(server.getInstructions())
            .jsonMapper(new JacksonMcpJsonMapper(mapper))
            .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
            .validateToolInputs(false)
            .tools(LegacyTools.specifications(specs.orderedStream(), runner))
            .immediateExecution(true)
            .build();
    log.info(
        "Clients of the protocol revisions {} are served next to the revision {}",
        legacyServerTransport.protocolVersions(),
        LegacyHeaders.MODERN_REVISION);
    return built;
  }

  /**
   * Takes the POST requests of older clients away from the router of the starter, which comes after
   * this one and keeps every other request for the endpoint.
   */
  @Bean
  @Order(Ordered.HIGHEST_PRECEDENCE)
  RouterFunction<ServerResponse> legacyServerRouterFunction(
      LegacyHttpTransport legacyServerTransport, McpServerModernProperties modern) {
    return RouterFunctions.route()
        .POST(
            modern.getMcpEndpoint(),
            request ->
                LegacyHeaders.fromOlderClient(request, legacyServerTransport.protocolVersions()),
            legacyServerTransport::handle)
        .build();
  }
}
