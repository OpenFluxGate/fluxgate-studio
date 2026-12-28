package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.MultipartConfigElement;
import java.util.stream.IntStream;
import org.apache.coyote.AbstractProtocol;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;

/**
 * The settings of the web server reach it. A setting whose name is spelled wrong changes nothing
 * and says nothing, so the running server is asked.
 */
@StudioMcpHttpTest
class ServerSettingsHttpTest {

  @LocalServerPort private int port;

  @Autowired private ServletWebServerApplicationContext application;

  private final StubIssuer issuer = TestEnvironment.issuer();

  private AbstractProtocol<?> webServer() {
    TomcatWebServer server = (TomcatWebServer) application.getWebServer();
    return (AbstractProtocol<?>) server.getTomcat().getConnector().getProtocolHandler();
  }

  @Test
  void fiftyWorkersStayFreeOfRequestsWithAToken() {
    assertThat(webServer().getMaxThreads()).isEqualTo(RequestEntryConfiguration.PLACES + 50);
  }

  @Test
  void connectionsAreLimitedInNumberAndTime() {
    assertThat(webServer().getMaxConnections()).isEqualTo(2_000);
    assertThat(webServer().getConnectionTimeout()).isEqualTo(10_000);
    assertThat(webServer().getKeepAliveTimeout()).isEqualTo(60_000);
  }

  /** The token of a person in many groups is larger than the usual limit for a request head. */
  @Test
  void aTokenOfTwelveThousandCharactersIsRead() {
    String token =
        issuer.mint(
            issuer
                .token("settings-large-token")
                .claim(
                    "groups",
                    IntStream.range(1_000, 1_420)
                        .mapToObj("/company/team-%d"::formatted)
                        .toList()));
    assertThat(token.length()).isBetween(11_000, 13_000);
    assertThat(new McpTestClient(port).listTools(token).status()).isEqualTo(200);
  }

  @Test
  void nothingIsPreparedForFormsWithParts() {
    assertThat(application.getBeansOfType(MultipartConfigElement.class)).isEmpty();
  }

  /**
   * What discovery says cannot change while the server runs. Only the caller itself may keep it.
   */
  @Test
  void aClientMayKeepTheAnswerToDiscoveryForFiveMinutes() {
    Reply discovery = new McpTestClient(port).discover(issuer.mint("settings-discovery"));
    assertThat(discovery.result().path("ttlMs").asLong()).isEqualTo(300_000);
    assertThat(discovery.result().path("cacheScope").asString()).isEqualTo("private");
  }
}
