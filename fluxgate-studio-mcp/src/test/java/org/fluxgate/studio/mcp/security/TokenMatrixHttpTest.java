package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;

/** The token rules of the endpoint with exact status codes and header values. */
@StudioMcpHttpTest
class TokenMatrixHttpTest {

  private static final String PLAIN_CHALLENGE =
      "Bearer resource_metadata=\""
          + TestEnvironment.RESOURCE_METADATA_URL
          + "\", scope=\"studio.read\"";
  private static final String INSUFFICIENT_SCOPE_CHALLENGE =
      "Bearer error=\"insufficient_scope\", error_description=\"The request requires higher"
          + " privileges than provided by the access token.\","
          + " error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\","
          + " scope=\"studio.read\", resource_metadata=\""
          + TestEnvironment.RESOURCE_METADATA_URL
          + "\"";
  private static final String REJECTED_BY_ISSUER_CHALLENGE =
      "Bearer error=\"invalid_token\", error_description=\"The access token is no longer"
          + " accepted by the authorization server\","
          + " error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\","
          + " resource_metadata=\""
          + TestEnvironment.RESOURCE_METADATA_URL
          + "\", scope=\"studio.read\"";

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  private Reply probe(String token) {
    return client.callTool(token, ProbeToolConfiguration.PROBE_TOOL, Map.of("marker", "matrix"));
  }

  private static void assertRefused(Reply reply, int status) {
    assertThat(reply.status()).isEqualTo(status);
    assertThat(reply.body()).isEmpty();
    assertThat(reply.headerValues("Set-Cookie")).isEmpty();
    assertThat(reply.header("Content-Type")).isNull();
  }

  @Test
  void noTokenIsAnswered401WithTheFixedChallengeAndAnEmptyBody() {
    int callsBefore = ProbeToolConfiguration.calls();
    for (Reply reply : List.of(client.discover(null), client.listTools(null), probe(null))) {
      assertRefused(reply, 401);
      assertThat(reply.headerValues("WWW-Authenticate")).containsExactly(PLAIN_CHALLENGE);
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
  }

  @Test
  void validTokenReachesDiscoveryListingAndTheTool() {
    String token = issuer.mint("matrix-valid");

    Reply discover = client.discover(token);
    assertThat(discover.status()).isEqualTo(200);
    assertThat(discover.result().path("supportedVersions").path(0).asString())
        .isEqualTo("2026-07-28");
    assertThat(discover.result().path("capabilities").propertyNames()).containsExactly("tools");

    Reply list = client.listTools(token);
    assertThat(list.status()).isEqualTo(200);
    List<String> names = new ArrayList<>();
    list.result().path("tools").forEach(tool -> names.add(tool.path("name").asString()));
    assertThat(names).contains(ProbeToolConfiguration.PROBE_TOOL);
    assertThat(list.result().path("ttlMs").asLong()).isEqualTo(300_000L);

    Reply call = probe(token);
    assertThat(call.status()).isEqualTo(200);
    assertThat(call.structured().path("subject").asString()).isEqualTo("matrix-valid");
    assertThat(call.structured().path("clientId").asString()).isEqualTo("test-client");
    assertThat(call.structured().path("upstream").asString()).isEqualTo("GRANTED");
    for (Reply reply : List.of(discover, list, call)) {
      assertThat(reply.headerValues("Set-Cookie")).isEmpty();
      assertThat(reply.headerValues("WWW-Authenticate")).isEmpty();
    }
  }

  @Test
  void scopeAmongOthersAndAudienceAmongOthersAreAccepted() {
    String token =
        issuer.mint(
            issuer
                .token("matrix-many")
                .scope("openid studio.read profile")
                .audience(
                    "https://other.example/api", TestEnvironment.PUBLIC_URL, StubIssuer.CLIENT_ID));
    assertThat(probe(token).status()).isEqualTo(200);
  }

  @Test
  void invalidTokensAreAnswered401WithTheErrorAndTheSameMetadataAndScope() {
    Map<String, String> tokens = new LinkedHashMap<>();
    tokens.put("expired beyond the skew", issuer.mint(issuer.token("m-1").expiresIn(-14)));
    tokens.put("not valid yet", issuer.mint(issuer.token("m-2").notBeforeIn(30)));
    tokens.put("other issuer", issuer.mint(issuer.token("m-3").issuer("https://evil.example")));
    tokens.put(
        "other audience", issuer.mint(issuer.token("m-4").audience("https://other.example/mcp")));
    tokens.put("no audience", issuer.mint(issuer.token("m-5").withoutAudience()));
    tokens.put("audience is only the client", issuer.mint(issuer.token("m-6").audience("ai-app")));
    tokens.put(
        "audience with a trailing slash",
        issuer.mint(issuer.token("m-7").audience(TestEnvironment.PUBLIC_URL + "/")));
    tokens.put(
        "audience without the path",
        issuer.mint(issuer.token("m-8").audience("https://mcp.fluxgate.test")));
    tokens.put(
        "audience in other case",
        issuer.mint(issuer.token("m-9").audience("https://MCP.fluxgate.test/mcp")));
    tokens.put("signed by another key", issuer.mint(issuer.token("m-10").key("rogue")));
    tokens.put("unknown key id", issuer.mint(issuer.token("m-11").key("unknown")));
    tokens.put("key confusion", issuer.mint(issuer.token("m-12").algorithm("HS256")));
    tokens.put("unsigned", issuer.mint(issuer.token("m-13").algorithm("none")));
    tokens.put("right key, other algorithm", issuer.mint(issuer.token("m-18").algorithm("RS512")));
    tokens.put("not a token", "this-is-not-a-token");
    tokens.put("no expiry", issuer.mint(issuer.token("m-14").withoutExpiry()));
    tokens.put("no subject", issuer.mint(issuer.token("m-15").withoutSubject()));
    tokens.put("empty subject", issuer.mint(issuer.token("")));
    tokens.put("blank subject", issuer.mint(issuer.token("   ")));
    tokens.put("type of another kind", issuer.mint(issuer.token("m-17").type("at+jwt")));

    int callsBefore = ProbeToolConfiguration.calls();
    int exchangesBefore = issuer.exchanges().size();
    tokens.forEach(
        (name, token) -> {
          Reply reply = probe(token);
          assertThat(reply.status()).as(name).isEqualTo(401);
          assertThat(reply.body()).as(name).isEmpty();
          assertThat(reply.headerValues("Set-Cookie")).as(name).isEmpty();
          List<String> challenges = reply.headerValues("WWW-Authenticate");
          assertThat(challenges).as(name).hasSize(1);
          String challenge = challenges.get(0);
          assertThat(challenge)
              .as(name)
              .startsWith("Bearer error=\"invalid_token\", error_description=\"")
              .contains("resource_metadata=\"" + TestEnvironment.RESOURCE_METADATA_URL + "\"")
              .endsWith(", scope=\"studio.read\"");
          assertThat(challenge.contains(token)).as(name).isFalse();
        });
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
    assertThat(issuer.exchanges()).hasSize(exchangesBefore);
  }

  @Test
  void aTokenWithoutATypeHeaderIsAcceptedLikeOneOfTheUsualType() {
    String token = issuer.mint(issuer.token("matrix-no-type").type(null));
    assertThat(probe(token).status()).isEqualTo(200);
  }

  @Test
  void theChallengeForAMissingSubjectNamesTheClaim() {
    Reply reply = probe(issuer.mint(issuer.token("m-16").withoutSubject()));
    assertThat(reply.header("WWW-Authenticate")).contains("sub is required");
  }

  @Test
  void tokenWithoutTheScopeIsAnswered403WithTheScopeAndTheMetadata() {
    Map<String, String> tokens = new LinkedHashMap<>();
    tokens.put("other scope", issuer.mint(issuer.token("m-20").scope("openid profile")));
    tokens.put("no scope claim", issuer.mint(issuer.token("m-21").scope(null)));
    tokens.put("look alike scope", issuer.mint(issuer.token("m-22").scope("studio.reader")));
    tokens.put("scope in other case", issuer.mint(issuer.token("m-23").scope("Studio.Read")));
    tokens.put(
        "scope in the claim of another product",
        issuer.mint(issuer.token("m-24").scope(null).claim("scp", "studio.read")));
    tokens.put(
        "the same as a list",
        issuer.mint(issuer.token("m-25").scope(null).claim("scp", List.of("studio.read"))));

    int callsBefore = ProbeToolConfiguration.calls();
    int exchangesBefore = issuer.exchanges().size();
    tokens.forEach(
        (name, token) -> {
          Reply reply = probe(token);
          assertThat(reply.status()).as(name).isEqualTo(403);
          assertThat(reply.body()).as(name).isEmpty();
          assertThat(reply.headerValues("Set-Cookie")).as(name).isEmpty();
          assertThat(reply.headerValues("WWW-Authenticate"))
              .as(name)
              .containsExactly(INSUFFICIENT_SCOPE_CHALLENGE);
        });
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
    assertThat(issuer.exchanges()).as("no exchange for a refused request").hasSize(exchangesBefore);
  }

  @Test
  void tokenInTheQueryStringOrInAFormBodyIsNotRead() {
    String token = issuer.mint("matrix-query");
    String body = McpTestClient.listToolsBody();
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "application/json");
    headers.put("MCP-Protocol-Version", McpTestClient.MODERN);
    headers.put("Mcp-Method", "tools/list");

    Reply query = client.send("POST", "/mcp?access_token=" + token, headers, body);
    assertRefused(query, 401);
    assertThat(query.headerValues("WWW-Authenticate")).containsExactly(PLAIN_CHALLENGE);

    Reply form =
        client.send(
            "POST",
            "/mcp",
            Map.of("Content-Type", "application/x-www-form-urlencoded"),
            "access_token=" + token);
    assertRefused(form, 401);
    assertThat(form.headerValues("WWW-Authenticate")).containsExactly(PLAIN_CHALLENGE);
  }

  @Test
  void tokenInsideTheSkewPassesTheServerAndIsThenJudgedByTheIssuer() {
    String expired = issuer.mint(issuer.token("matrix-skew-expired").expiresIn(-4));
    Reply reply = probe(expired);
    assertRefused(reply, 401);
    assertThat(reply.headerValues("WWW-Authenticate"))
        .containsExactly(REJECTED_BY_ISSUER_CHALLENGE);
    assertThat(issuer.exchangesOf("matrix-skew-expired")).hasSize(1);

    String early = issuer.mint(issuer.token("matrix-skew-early").notBeforeIn(4));
    assertThat(probe(early).status()).isEqualTo(200);
  }

  @Test
  void aMalformedAuthorizationHeaderIsAnswered401() {
    Reply reply =
        client.send(
            "POST",
            "/mcp",
            Map.of(
                "Authorization", "Bearer not a token at all", "Content-Type", "application/json"),
            McpTestClient.listToolsBody());
    assertRefused(reply, 401);
    assertThat(reply.header("WWW-Authenticate")).startsWith("Bearer error=\"invalid_token\"");

    Reply basic =
        client.send(
            "POST",
            "/mcp",
            Map.of("Authorization", "Basic dXNlcjpwYXNz", "Content-Type", "application/json"),
            McpTestClient.listToolsBody());
    assertRefused(basic, 401);
    assertThat(basic.headerValues("WWW-Authenticate")).containsExactly(PLAIN_CHALLENGE);
  }

  @Test
  void otherMethodsOnTheEndpointNeedATokenToo() {
    for (String method : List.of("GET", "DELETE", "PUT", "OPTIONS", "HEAD", "PATCH")) {
      Reply reply = client.send(method, "/mcp", Map.of(), (String) null);
      assertThat(reply.status()).as(method).isEqualTo(401);
      assertThat(reply.headerValues("WWW-Authenticate"))
          .as(method)
          .containsExactly(PLAIN_CHALLENGE);
    }
    String token = issuer.mint("matrix-methods");
    for (String method : List.of("GET", "DELETE", "PUT")) {
      Reply reply =
          client.send(method, "/mcp", Map.of("Authorization", "Bearer " + token), (String) null);
      assertThat(reply.status()).as(method).isEqualTo(405);
      assertThat(reply.header("Allow")).as(method).isEqualTo("POST");
    }
  }
}
