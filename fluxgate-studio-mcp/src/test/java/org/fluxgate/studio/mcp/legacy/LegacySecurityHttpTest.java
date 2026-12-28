package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StubIssuer.Mode;
import org.fluxgate.studio.mcp.support.StubIssuer.Script;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The filters in front of the endpoint as a client of an older protocol revision meets them. They
 * are the filters of the current revision, so every refusal has the same status, the same challenge
 * and the same empty body, for the handshake, the listing and a call alike. A token exchange that
 * fails lets the handshake and the listing pass and fails the call before the Admin API is asked.
 */
@StudioMcpHttpTest
class LegacySecurityHttpTest {

  private static final int LIMIT = 262_144;
  private static final String PROBE = ProbeToolConfiguration.PROBE_TOOL;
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
  private static final String REJECTED_CHALLENGE =
      "Bearer error=\"invalid_token\", error_description=\"The access token is no longer"
          + " accepted by the authorization server\","
          + " error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\","
          + " resource_metadata=\""
          + TestEnvironment.RESOURCE_METADATA_URL
          + "\", scope=\"studio.read\"";
  private static final String MISCONFIGURED =
      "The server is not set up correctly. An operator has to check its log.";
  private static final String UNAVAILABLE =
      "The sign in service is not available right now. Try again in a little while.";

  /** Texts of the stub that belong to the authorization server and must never reach a client. */
  private static final List<String> ISSUER_TEXTS =
      List.of(
          "Client not allowed to exchange",
          "unauthorized_client",
          "Client is not within the token audience",
          "Requested audience not available",
          "Invalid token",
          "Token is not active",
          "invalid_grant",
          "internal error");

  /** What a failed token exchange must look like to the caller of a tool. */
  private record Failed(Script script, String code, String sentence) {}

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private LegacyTestClient client;

  @BeforeEach
  void setUp() {
    client = new LegacyTestClient(port);
  }

  private static String probeCall(String marker) {
    ObjectNode arguments = LegacyTestClient.JSON.createObjectNode().put("marker", marker);
    return LegacyTestClient.callRequest(PROBE, arguments).toString();
  }

  // The requests of an older client, which are the handshake, the listing and a call.
  private Map<String, Reply> everyRequest(Map<String, String> headers) {
    Map<String, Reply> replies = new LinkedHashMap<>();
    replies.put(
        "handshake",
        client.post(headers, LegacyTestClient.initializeRequest("2025-06-18").toString()));
    replies.put(
        "listing", client.post(headers, LegacyTestClient.request("tools/list", null).toString()));
    replies.put("call", client.post(headers, probeCall("security")));
    return replies;
  }

  private Map<String, Reply> everyRequest(String token) {
    return everyRequest(LegacyTestClient.headers(token, LegacyTestClient.REVISION));
  }

  private static void assertRefused(Reply reply, int status, String name) {
    assertThat(reply.status()).as(name).isEqualTo(status);
    assertThat(reply.body()).as(name).isEmpty();
    assertThat(reply.header("Content-Type")).as(name).isNull();
    LegacyTestClient.assertStateless(reply);
  }

  /** A well formed probe call of an older client whose JSON text has exactly the given size. */
  private static ObjectNode probeCallOfSize(int bytes) {
    ObjectNode arguments = LegacyTestClient.JSON.createObjectNode().put("marker", "");
    ObjectNode request = LegacyTestClient.callRequest(PROBE, arguments);
    int padding = bytes - request.toString().getBytes(StandardCharsets.UTF_8).length;
    ((ObjectNode) request.path("params").path("arguments")).put("marker", "a".repeat(padding));
    assertThat(request.toString().getBytes(StandardCharsets.UTF_8)).hasSize(bytes);
    return request;
  }

  private static HttpRequest.BodyPublisher chunked(ObjectNode request) {
    byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
    return HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes));
  }

  @Test
  void noTokenIsAnswered401WithTheFixedChallengeAndAnEmptyBody() {
    int callsBefore = ProbeToolConfiguration.calls();
    int exchangesBefore = issuer.exchanges().size();
    Map<String, Reply> replies = everyRequest((String) null);
    replies.put("notification", client.initialized(null));
    replies.put("ping", client.ping(null));
    replies.put(
        "handshake without a version header", client.initialize(null, LegacyTestClient.REVISION));

    replies.forEach(
        (name, reply) -> {
          assertRefused(reply, 401, name);
          assertThat(reply.headerValues("WWW-Authenticate"))
              .as(name)
              .containsExactly(PLAIN_CHALLENGE);
        });
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
    assertThat(issuer.exchanges()).hasSize(exchangesBefore);
  }

  @Test
  void anInvalidTokenIsAnswered401WithTheErrorAndTheSameMetadataAndScope() {
    Map<String, String> tokens = new LinkedHashMap<>();
    tokens.put("expired", issuer.mint(issuer.token("legacy-sec-1").expiresIn(-60)));
    tokens.put(
        "other audience",
        issuer.mint(issuer.token("legacy-sec-2").audience("https://other.example/mcp")));
    tokens.put("signed by another key", issuer.mint(issuer.token("legacy-sec-3").key("rogue")));
    tokens.put("unsigned", issuer.mint(issuer.token("legacy-sec-4").algorithm("none")));
    tokens.put("no subject", issuer.mint(issuer.token("legacy-sec-5").withoutSubject()));
    tokens.put("not a token", "this-is-not-a-token");
    int callsBefore = ProbeToolConfiguration.calls();
    int exchangesBefore = issuer.exchanges().size();

    tokens.forEach(
        (kind, token) ->
            everyRequest(token)
                .forEach(
                    (request, reply) -> {
                      String name = kind + ", " + request;
                      assertRefused(reply, 401, name);
                      List<String> challenges = reply.headerValues("WWW-Authenticate");
                      assertThat(challenges.size()).as(name).isEqualTo(1);
                      assertThat(challenges.get(0).contains(token))
                          .as("the challenge does not repeat the token, %s", name)
                          .isFalse();
                      assertThat(challenges.get(0))
                          .as(name)
                          .startsWith("Bearer error=\"invalid_token\", error_description=\"")
                          .contains(
                              "resource_metadata=\"" + TestEnvironment.RESOURCE_METADATA_URL + "\"")
                          .endsWith(", scope=\"studio.read\"");
                    }));
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
    assertThat(issuer.exchanges()).hasSize(exchangesBefore);
  }

  @Test
  void aTokenWithoutTheScopeIsAnswered403WithTheScopeAndTheMetadata() {
    Map<String, String> tokens = new LinkedHashMap<>();
    tokens.put("other scope", issuer.mint(issuer.token("legacy-sec-10").scope("openid profile")));
    tokens.put("no scope claim", issuer.mint(issuer.token("legacy-sec-11").scope(null)));
    tokens.put(
        "look alike scope", issuer.mint(issuer.token("legacy-sec-12").scope("studio.reader")));
    int callsBefore = ProbeToolConfiguration.calls();
    int exchangesBefore = issuer.exchanges().size();

    tokens.forEach(
        (kind, token) ->
            everyRequest(token)
                .forEach(
                    (request, reply) -> {
                      String name = kind + ", " + request;
                      assertRefused(reply, 403, name);
                      assertThat(reply.headerValues("WWW-Authenticate"))
                          .as(name)
                          .containsExactly(INSUFFICIENT_SCOPE_CHALLENGE);
                    }));
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
    assertThat(issuer.exchanges()).as("no exchange for a refused request").hasSize(exchangesBefore);
  }

  @Test
  void anOriginThatIsNotListedIsAnswered403WithAndWithoutAToken() {
    String token = issuer.mint("legacy-sec-origin");
    int callsBefore = ProbeToolConfiguration.calls();
    int exchangesBefore = issuer.exchanges().size();

    for (String bearer : new String[] {null, token}) {
      for (String origin : List.of("https://evil.example", "http://localhost:3000", "null")) {
        Map<String, String> headers = LegacyTestClient.headers(bearer, LegacyTestClient.REVISION);
        headers.put("Origin", origin);
        everyRequest(headers)
            .forEach(
                (request, reply) -> {
                  String name =
                      request + (bearer == null ? " without" : " with") + " token, " + origin;
                  assertThat(reply.status()).as(name).isEqualTo(403);
                  assertThat(reply.headerValues("WWW-Authenticate")).as(name).isEmpty();
                  assertThat(reply.headerValues("Access-Control-Allow-Origin")).as(name).isEmpty();
                  assertThat(reply.body()).as(name).isEqualTo("Invalid Origin header");
                  ToolAssertions.assertNoLeak(reply);
                  LegacyTestClient.assertStateless(reply);
                });
      }
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
    assertThat(issuer.exchanges()).hasSize(exchangesBefore);

    Map<String, String> noOrigin = LegacyTestClient.headers(token, LegacyTestClient.REVISION);
    noOrigin.put("Origin", "");
    assertThat(client.post(noOrigin, probeCall("empty origin")).status())
        .as("an empty Origin header counts as no origin")
        .isEqualTo(200);
  }

  @Test
  void aBodyAboveTheLimitIsAnswered413AndABodyOfExactlyTheLimitIsServed() {
    String subject = "legacy-sec-size";
    String token = issuer.mint(subject);
    int callsBefore = ProbeToolConfiguration.calls();

    ObjectNode announced = probeCallOfSize(LIMIT + 1);
    for (String bearer : new String[] {null, token}) {
      String name = bearer == null ? "without token" : "with token";
      Reply reply =
          client.post(
              LegacyTestClient.headers(bearer, LegacyTestClient.REVISION), announced.toString());
      assertRefused(reply, 413, name);
      assertThat(reply.headerValues("WWW-Authenticate")).as(name).isEmpty();
    }

    ObjectNode streamed = probeCallOfSize(LIMIT + 40_000);
    Reply tooLarge =
        client
            .modern()
            .send(
                "POST",
                "/mcp",
                LegacyTestClient.headers(token, LegacyTestClient.REVISION),
                chunked(streamed));
    assertRefused(tooLarge, 413, "a body without an announced length");
    Reply unknownCaller =
        client
            .modern()
            .send(
                "POST",
                "/mcp",
                LegacyTestClient.headers(null, LegacyTestClient.REVISION),
                chunked(streamed));
    assertRefused(unknownCaller, 401, "a large body without a token is never read");
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);

    ObjectNode exact = probeCallOfSize(LIMIT);
    Reply served = client.post(token, exact.toString());
    assertThat(served.status()).isEqualTo(200);
    assertThat(served.structured().path("subject").asString()).isEqualTo(subject);
    assertThat(served.structured().path("markerLength").asInt())
        .isEqualTo(exact.path("params").path("arguments").path("marker").asString().length());

    Reply small =
        client
            .modern()
            .send(
                "POST",
                "/mcp",
                LegacyTestClient.headers(token, LegacyTestClient.REVISION),
                chunked(probeCallOfSize(4_000)));
    assertThat(small.status()).isEqualTo(200);
    assertThat(small.structured().path("subject").asString()).isEqualTo(subject);
  }

  @Test
  void aTokenThatTheIssuerRejectsIsAnswered401ForTheHandshakeTheListingAndACall() {
    for (Mode mode : List.of(Mode.INVALID_TOKEN, Mode.INVALID_GRANT)) {
      String subject = "legacy-sec-rejected-" + mode;
      issuer.script(subject, Script.of(mode));
      adminApi.subject(subject).serve("me.user");
      String token = issuer.mint(subject);
      int callsBefore = ProbeToolConfiguration.calls();

      Map<String, Reply> replies = everyRequest(token);
      replies.put("access", client.callTool(token, ToolNames.GET_ACCESS, Map.of()));
      replies.put("notification", client.initialized(token));
      replies.forEach(
          (request, reply) -> {
            String name = mode + ", " + request;
            assertRefused(reply, 401, name);
            assertThat(reply.headerValues("WWW-Authenticate"))
                .as(name)
                .containsExactly(REJECTED_CHALLENGE);
          });

      assertThat(ProbeToolConfiguration.calls()).as(mode.name()).isEqualTo(callsBefore);
      assertThat(adminApi.requestsOf(subject)).as(mode.name()).isEmpty();
      assertThat(issuer.exchangesOf(subject)).as("the rejection is remembered").hasSize(1);
    }
  }

  @Test
  void aFailedExchangeFailsEveryCallBeforeTheAdminApiIsAskedButNotTheHandshakeOrTheListing() {
    Map<String, Failed> cases = new LinkedHashMap<>();
    cases.put(
        "legacy-sec-issuer-error",
        new Failed(Script.of(Mode.SERVER_ERROR), "backend_unavailable", UNAVAILABLE));
    cases.put(
        "legacy-sec-issuer-reset",
        new Failed(Script.of(Mode.CONNECTION_RESET), "backend_unavailable", UNAVAILABLE));
    cases.put(
        "legacy-sec-wrong-audience",
        new Failed(Script.user().withAudience("some-other-api"), "backend_error", MISCONFIGURED));
    cases.put(
        "legacy-sec-unauthorized-client",
        new Failed(Script.of(Mode.UNAUTHORIZED_CLIENT), "backend_error", MISCONFIGURED));
    cases.put(
        "legacy-sec-garbage", new Failed(Script.of(Mode.GARBAGE), "backend_error", MISCONFIGURED));
    cases.put(
        "legacy-sec-role-admin",
        new Failed(Script.user().withRoles("admin"), "backend_error", MISCONFIGURED));
    cases.put(
        "legacy-sec-role-user-and-admin",
        new Failed(Script.user().withRoles("user", "admin"), "backend_error", MISCONFIGURED));

    cases.forEach(
        (subject, failed) -> {
          issuer.script(subject, failed.script());
          adminApi.subject(subject).serve("me.user");
          String token = issuer.mint(subject);
          int callsBefore = ProbeToolConfiguration.calls();

          Reply handshake = client.initialize(token, LegacyTestClient.REVISION);
          assertThat(handshake.status()).as(subject).isEqualTo(200);
          assertThat(handshake.result().path("protocolVersion").asString())
              .as(subject)
              .isEqualTo(LegacyTestClient.REVISION);
          Reply listing = client.listTools(token);
          assertThat(listing.status()).as(subject).isEqualTo(200);
          assertThat(listing.result().path("tools").size()).as(subject).isPositive();
          assertThat(client.ping(token).status()).as(subject).isEqualTo(200);

          for (Reply reply :
              List.of(
                  client.callTool(token, ToolNames.GET_ACCESS, Map.of()),
                  client.callTool(token, PROBE, Map.of("marker", "exchange")))) {
            assertThat(issuer.issuedTokens().stream().anyMatch(reply.body()::contains))
                .as("no token of the issuer in the answer for %s", subject)
                .isFalse();
            assertThat(reply.body().contains(token))
                .as("no token of the caller in the answer for %s", subject)
                .isFalse();
            LegacyTestClient.assertJsonAnswer(reply, 200);
            JsonNode error = ToolAssertions.assertToolError(reply, failed.code());
            assertThat(error.path("message").asString()).as(subject).isEqualTo(failed.sentence());
            ToolAssertions.assertNoLeak(reply);
            assertThat(reply.body()).as(subject).doesNotContain(ISSUER_TEXTS);
          }

          assertThat(ProbeToolConfiguration.calls())
              .as("the body of the tool never ran for " + subject)
              .isEqualTo(callsBefore);
          assertThat(adminApi.requestsOf(subject))
              .as("no request to the Admin API for " + subject)
              .isEmpty();
        });

    String recovered = "legacy-sec-issuer-error";
    issuer.script(recovered, Script.user());
    String token = issuer.mint(recovered);
    Reply later = client.callTool(token, ToolNames.GET_ACCESS, Map.of());
    assertThat(
            client.assertSuccess(token, ToolNames.GET_ACCESS, later).path("readOnly").asBoolean())
        .as("after the issuer is back")
        .isTrue();
    assertThat(adminApi.requestsOf(recovered)).hasSize(1);
  }

  @Test
  void theBodyOfAToolGetsTheExchangedTokenAndNeverTheTokenOfTheCaller() {
    String subject = "legacy-sec-upstream";
    String token = issuer.mint(subject);

    assertThat(client.initialize(token, LegacyTestClient.REVISION).status()).isEqualTo(200);
    assertThat(client.listTools(token).status()).isEqualTo(200);
    Reply reply = client.callTool(token, PROBE, Map.of("marker", "exchange"));
    for (int i = 0; i < 4; i++) {
      assertThat(client.callTool(token, PROBE, Map.of("marker", "again")).status()).isEqualTo(200);
    }

    assertThat(reply.body().contains(token)).as("the token of the caller stays out").isFalse();
    assertThat(issuer.issuedTokens().stream().anyMatch(reply.body()::contains))
        .as("the exchanged token stays out")
        .isFalse();
    JsonNode seen = client.assertSuccess(token, PROBE, reply);
    assertThat(issuer.exchangesOf(subject)).as("one token, one exchange").hasSize(1);
    assertThat(seen.path("upstream").asString()).isEqualTo("GRANTED");
    assertThat(seen.path("upstreamTokenSha256").asString())
        .isEqualTo(issuer.exchangesOf(subject).get(0).issuedTokenSha256())
        .isNotEqualTo(StubIssuer.sha256(token));
    assertThat(seen.path("subject").asString()).isEqualTo(subject);
    assertThat(seen.path("clientId").asString()).isEqualTo("test-client");
    assertThat(seen.path("callText").asString()).isEqualTo("ToolCall[subject=" + subject + "]");
  }

  @Test
  void aTokenInTheQueryStringIsNotRead() {
    String token = issuer.mint("legacy-sec-query");
    int callsBefore = ProbeToolConfiguration.calls();
    Reply reply;
    try {
      reply =
          client
              .modern()
              .send(
                  "POST",
                  "/mcp?access_token=" + token,
                  LegacyTestClient.headers(null, LegacyTestClient.REVISION),
                  probeCall("query"));
    } catch (IllegalStateException failed) {
      // The message of the failure names the path, and the path holds the token.
      throw new AssertionError("The request with a token in the query string could not be sent");
    }
    assertRefused(reply, 401, "token in the query string");
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
    assertThat(reply.headerValues("WWW-Authenticate")).containsExactly(PLAIN_CHALLENGE);
  }
}
