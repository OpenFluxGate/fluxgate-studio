package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.common.McpTransportContext;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.fluxgate.studio.mcp.ops.ToolCallLog;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerModernProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.util.ServletRequestPathUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * The two decisions of the configuration for older clients without a server around them. One is
 * whether the configuration exists at all, the other is which request of the shared path it takes.
 */
class LegacyServerConfigurationTest {

  private static final String PROPERTY = "fluxgate.studio.mcp.legacy-clients.enabled";
  private static final String MARKER_BEAN = "guardedMarker";
  private static final List<HttpMessageConverter<?>> CONVERTERS =
      List.of(new ByteArrayHttpMessageConverter());
  private static final List<String> SERVED = List.of("2025-03-26", "2025-06-18", "2025-11-25");

  /** Guarded by the same condition as the configuration of the product. */
  @Configuration(proxyBeanMethods = false)
  @Conditional(LegacyClientsCondition.class)
  static class Guarded {

    @Bean
    String guardedMarker() {
      return "served";
    }
  }

  private final ApplicationContextRunner contexts =
      new ApplicationContextRunner().withUserConfiguration(Guarded.class);

  private static ServerRequest request(String method, String path, String... headers) {
    MockHttpServletRequest servlet = new MockHttpServletRequest(method, path);
    for (int i = 0; i < headers.length; i += 2) {
      servlet.addHeader(headers[i], headers[i + 1]);
    }
    servlet.setContent("{}".getBytes(StandardCharsets.UTF_8));
    ServletRequestPathUtils.parseAndCache(servlet);
    return ServerRequest.create(servlet, CONVERTERS);
  }

  private static boolean fromOlderClient(ServerRequest request) {
    return LegacyHeaders.fromOlderClient(request, SERVED);
  }

  @Test
  void theConfigurationOfTheProductIsGuardedByTheConditionAndNamesTheRightProperty() {
    Conditional guard = LegacyServerConfiguration.class.getAnnotation(Conditional.class);

    assertThat(guard).isNotNull();
    assertThat(guard.value()).containsExactly(LegacyClientsCondition.class);
    assertThat(LegacyClientsCondition.PROPERTY).isEqualTo(PROPERTY);
  }

  @Test
  void withoutThePropertyOlderClientsAreServed() {
    contexts.run(context -> assertThat(context).hasBean(MARKER_BEAN));
  }

  @Test
  void everySpellingOfTrueThatThePropertiesAcceptSwitchesTheServerOn() {
    for (String value : List.of("true", "TRUE", "True", "on", "ON", "yes", "1")) {
      contexts
          .withPropertyValues(PROPERTY + "=" + value)
          .run(context -> assertThat(context).as(value).hasBean(MARKER_BEAN));
    }
    contexts
        .withPropertyValues("fluxgate.studio.mcp.legacyClients.enabled=true")
        .run(context -> assertThat(context).hasBean(MARKER_BEAN));
    contexts
        .withSystemProperties(PROPERTY + "=yes")
        .run(context -> assertThat(context).hasBean(MARKER_BEAN));
  }

  @Test
  void everySpellingOfFalseThatThePropertiesAcceptSwitchesTheServerOff() {
    for (String value : List.of("false", "FALSE", "False", "off", "OFF", "no", "0")) {
      contexts
          .withPropertyValues(PROPERTY + "=" + value)
          .run(context -> assertThat(context).as(value).doesNotHaveBean(MARKER_BEAN));
    }
    contexts
        .withPropertyValues("fluxgate.studio.mcp.legacyClients.enabled=false")
        .run(context -> assertThat(context).doesNotHaveBean(MARKER_BEAN));
    contexts
        .withPropertyValues("fluxgate.studio.mcp.legacy_clients.enabled=off")
        .run(context -> assertThat(context).doesNotHaveBean(MARKER_BEAN));
    contexts
        .withSystemProperties(PROPERTY + "=no")
        .run(context -> assertThat(context).doesNotHaveBean(MARKER_BEAN));
  }

  @Test
  void aValueThatIsNoSwitchStopsTheStart() {
    for (String value : List.of("maybe", "2", "enabled", "tru")) {
      contexts
          .withPropertyValues(PROPERTY + "=" + value)
          .run(
              context -> {
                assertThat(context).as(value).hasFailed();
                assertThat(context.getStartupFailure()).hasStackTraceContaining(PROPERTY);
              });
    }
  }

  @Test
  void aPostWithoutTheSignsOfTheCurrentRevisionIsOneOfAnOlderClient() {
    assertThat(fromOlderClient(request("POST", "/mcp"))).isTrue();
    for (String revision :
        List.of(
            "2025-03-26",
            "2025-06-18",
            "2025-11-25",
            "2024-11-05",
            "2099-01-01",
            "",
            "2026-07-28 ",
            " 2026-07-28",
            "2026-07-28,2025-06-18",
            "2026-07-280",
            "\"2026-07-28\"")) {
      assertThat(fromOlderClient(request("POST", "/mcp", "MCP-Protocol-Version", revision)))
          .as(revision)
          .isTrue();
    }
    assertThat(
            fromOlderClient(
                request("POST", "/mcp", "Mcp-Name", "some_tool", "Mcp-Session-Id", "s")))
        .as("only the method header and the revision decide")
        .isTrue();
    assertThat(
            fromOlderClient(
                request(
                    "POST",
                    "/mcp",
                    "MCP-Protocol-Version",
                    "2025-06-18",
                    "MCP-Protocol-Version",
                    "2026-07-28")))
        .as("the first value of the version header decides, as on the other transport")
        .isTrue();
  }

  @Test
  void anOlderClientMayMirrorTheMethodWhenItNamesAServedRevisionOrOpensItsSession() {
    for (String revision : SERVED) {
      for (String method : List.of("initialize", "tools/list", "tools/call", "")) {
        assertThat(
                fromOlderClient(
                    request(
                        "POST", "/mcp", "MCP-METHOD", method, "mcp-protocol-version", revision)))
            .as(method + " " + revision)
            .isTrue();
      }
    }
    assertThat(fromOlderClient(request("POST", "/mcp", "Mcp-Method", "initialize"))).isTrue();
  }

  @Test
  void everyOtherPostWithTheMethodHeaderOrTheCurrentRevisionBelongsToTheOtherTransport() {
    for (String[] headers :
        List.of(
            new String[] {"Mcp-Method", "tools/call"},
            new String[] {"mcp-method", "tools/call"},
            new String[] {"Mcp-Method", ""},
            new String[] {"MCP-Protocol-Version", "2026-07-28"},
            new String[] {"mcp-protocol-version", "2026-07-28"},
            new String[] {"Mcp-Method", "Initialize"},
            new String[] {"Mcp-Method", "tools/list", "MCP-Protocol-Version", "2026-07-28"},
            new String[] {"Mcp-Method", "initialize", "MCP-Protocol-Version", "2026-07-28"},
            new String[] {"Mcp-Method", "initialize", "MCP-Protocol-Version", "2024-11-05"},
            new String[] {"Mcp-Method", "tools/list", "MCP-Protocol-Version", "2025-06-18 "},
            new String[] {"Mcp-Method", "tools/list", "MCP-Protocol-Version", ""},
            new String[] {
              "MCP-Protocol-Version", "2026-07-28", "MCP-Protocol-Version", "2025-06-18"
            })) {
      assertThat(fromOlderClient(request("POST", "/mcp", headers)))
          .as(String.join(" ", headers))
          .isFalse();
    }
  }

  @Test
  void theRouterTakesOnlyPostsOfOlderClientsOnTheEndpointOfTheOtherServer() throws Exception {
    LegacyHttpTransport transport =
        new LegacyHttpTransport(
            JsonMapper.builder().build(),
            headers -> {},
            request -> McpTransportContext.EMPTY,
            1024,
            new ToolCallLog());
    McpServerModernProperties modern = new McpServerModernProperties();
    RouterFunction<ServerResponse> router =
        new LegacyServerConfiguration().legacyServerRouterFunction(transport, modern);

    assertThat(modern.getMcpEndpoint()).isEqualTo("/mcp");
    assertThat(router.route(request("POST", "/mcp"))).isPresent();
    assertThat(router.route(request("POST", "/mcp", "MCP-Protocol-Version", "2025-06-18")))
        .isPresent();
    for (String method : List.of("GET", "DELETE", "PUT", "PATCH", "HEAD", "OPTIONS")) {
      assertThat(router.route(request(method, "/mcp"))).as(method).isEmpty();
    }
    for (String path : List.of("/", "/mcp/x", "/mcpx", "/other", "/api/mcp", "/MCP")) {
      assertThat(router.route(request("POST", path))).as(path).isEmpty();
    }
    assertThat(router.route(request("POST", "/mcp", "Mcp-Method", "tools/call"))).isEmpty();
    assertThat(router.route(request("POST", "/mcp", "MCP-Protocol-Version", "2026-07-28")))
        .isEmpty();

    modern.setMcpEndpoint("/elsewhere");
    RouterFunction<ServerResponse> moved =
        new LegacyServerConfiguration().legacyServerRouterFunction(transport, modern);

    assertThat(moved.route(request("POST", "/elsewhere"))).isPresent();
    assertThat(moved.route(request("POST", "/mcp"))).isEmpty();

    ServerResponse unwired =
        router.route(request("POST", "/mcp")).orElseThrow().handle(request("POST", "/mcp"));

    assertThat(unwired.statusCode().value())
        .as("the route leads to the transport, which has no server in this test")
        .isEqualTo(503);
  }
}
