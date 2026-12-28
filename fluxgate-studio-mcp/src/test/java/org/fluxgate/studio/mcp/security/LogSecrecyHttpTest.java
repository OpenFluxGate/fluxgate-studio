package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StubIssuer.Mode;
import org.fluxgate.studio.mcp.support.StubIssuer.Script;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

/**
 * Everything the application writes at the default log levels, from its start through every kind of
 * refusal and failure of the security layer, holds no token and no client secret. The application
 * of this class is its own, so that its start is part of the captured output.
 */
@StudioMcpHttpTest
@TestPropertySource(properties = "fluxgate.studio.mcp.exchange.cache-max=45s")
@ExtendWith(OutputCaptureExtension.class)
class LogSecrecyHttpTest {

  @LocalServerPort private int port;

  @Autowired private StudioMcpProperties properties;

  private final StubIssuer issuer = TestEnvironment.issuer();

  @Test
  void noTokenAndNoClientSecretIsWrittenAtTheDefaultLevels(CapturedOutput output) throws Exception {
    McpTestClient client = new McpTestClient(port);
    Map<String, Object> arguments = Map.of("marker", "log");
    String probe = ProbeToolConfiguration.PROBE_TOOL;

    String valid = issuer.mint("log-valid");
    assertThat(client.callTool(valid, probe, arguments).status()).isEqualTo(200);
    assertThat(client.listTools(valid).status()).isEqualTo(200);

    assertThat(client.callTool(null, probe, arguments).status()).isEqualTo(401);
    assertThat(client.callTool("this-is-not-a-token", probe, arguments).status()).isEqualTo(401);
    assertThat(
            client
                .callTool(issuer.mint(issuer.token("l-1").expiresIn(-60)), probe, arguments)
                .status())
        .isEqualTo(401);
    assertThat(
            client
                .callTool(issuer.mint(issuer.token("l-2").key("rogue")), probe, arguments)
                .status())
        .isEqualTo(401);
    assertThat(
            client
                .callTool(issuer.mint(issuer.token("l-3").withoutSubject()), probe, arguments)
                .status())
        .isEqualTo(401);
    assertThat(
            client
                .callTool(issuer.mint(issuer.token("l-4").scope("other")), probe, arguments)
                .status())
        .isEqualTo(403);

    Map<String, Script> scripts = new LinkedHashMap<>();
    scripts.put("log-rejected", Script.of(Mode.INVALID_TOKEN));
    scripts.put("log-admin", Script.user().withRoles("user", "admin"));
    scripts.put("log-wrong-audience", Script.user().withAudience("some-other-api"));
    scripts.put("log-rogue-key", Script.user().withKey("rogue"));
    scripts.put("log-unauthorized", Script.of(Mode.UNAUTHORIZED_CLIENT));
    scripts.put("log-garbage", Script.of(Mode.GARBAGE));
    scripts.put("log-server-error", Script.of(Mode.SERVER_ERROR));
    scripts.put("log-reset", Script.of(Mode.CONNECTION_RESET));
    scripts.forEach(
        (subject, script) -> {
          issuer.script(subject, script);
          int status = client.callTool(issuer.mint(subject), probe, arguments).status();
          assertThat(status).as(subject).isIn(200, 401);
        });

    String unknownKey = issuer.mint(issuer.token("log-key-outage").key("unknown"));
    issuer.keySetFailing(true);
    try {
      int status = client.callTool(unknownKey, probe, arguments).status();
      for (int i = 0; i < 100 && status == 401; i++) {
        Thread.sleep(100);
        status = client.callTool(unknownKey, probe, arguments).status();
      }
      assertThat(status).as("after the pause that follows the last good fetch").isEqualTo(503);
    } finally {
      issuer.keySetFailing(false);
    }
    assertThat(
            client
                .raw("POST", "/mcp;x=1", Map.of("Authorization", "Bearer " + valid), "{}")
                .status())
        .isEqualTo(400);
    assertThat(
            client
                .send("POST", "/mcp?access_token=" + valid, Map.of(), McpTestClient.listToolsBody())
                .status())
        .isEqualTo(401);
    Map<String, String> strayCharacter = Map.of("Authorization", "Bearer " + valid + "\r");
    assertThat(client.raw("POST", "/mcp", strayCharacter, "{}").status()).isEqualTo(400);
    Map<String, String> noCookie = Map.of("Cookie", "a " + valid);
    assertThat(client.raw("GET", "/actuator/health", noCookie, null).status()).isEqualTo(200);

    String written = output.getAll();
    assertThat(written.contains("HmacRequestStateCodec")).as("a key that nobody uses").isFalse();
    for (String expected :
        List.of(
            "Started LogSecrecyHttpTest",
            "Token exchange is not set up correctly",
            "Token exchange is not available",
            "The signing keys could not be fetched",
            "realm roles that are not allowed, [admin]")) {
      assertThat(written.contains(expected)).as(expected).isTrue();
    }

    List<String> misconfigured =
        written
            .lines()
            .filter(line -> line.contains("Token exchange is not set up correctly"))
            .toList();
    assertThat(misconfigured).as("one line for every wrong setup").hasSize(5);
    assertThat(misconfigured).allMatch(line -> line.contains(" ERROR "));

    List<String> secrets = new ArrayList<>();
    secrets.addAll(issuer.mintedTokens());
    secrets.addAll(issuer.issuedTokens());
    String secret = issuer.clientSecret();
    String id = properties.exchange().clientId();
    String encodedSecret = URLEncoder.encode(secret, StandardCharsets.UTF_8);
    secrets.add(secret);
    secrets.add(secret.substring(0, 24));
    secrets.add(encodedSecret);
    secrets.add(basic(id + ":" + secret));
    secrets.add(basic(URLEncoder.encode(id, StandardCharsets.UTF_8) + ":" + encodedSecret));
    assertThat(properties.exchange().clientSecret()).isEqualTo(secret);
    assertThat(secrets).hasSizeGreaterThan(20);

    long leaks = secrets.stream().filter(written::contains).count();
    assertThat(leaks).as("secrets found in the captured output").isZero();

    long signatures =
        secrets.stream()
            .filter(value -> value.chars().filter(c -> c == '.').count() == 2)
            .map(value -> value.substring(value.lastIndexOf('.') + 1))
            .filter(signature -> signature.length() > 40)
            .filter(written::contains)
            .count();
    assertThat(signatures).as("token signatures found in the captured output").isZero();

    assertThat(String.valueOf(properties).contains(secret)).isFalse();
    assertThat(String.valueOf(properties.exchange()).contains(secret)).isFalse();
  }

  private static String basic(String credentials) {
    return Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
  }
}
