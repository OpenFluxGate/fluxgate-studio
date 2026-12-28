package org.fluxgate.studio.mcp.exchange;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StubIssuer.ExchangeRecord;
import org.fluxgate.studio.mcp.support.StubIssuer.Mode;
import org.fluxgate.studio.mcp.support.StubIssuer.Script;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * The token exchange in front of the transport, seen from outside. The probe tool reports what a
 * tool would get, and the stub issuer reports what it was asked.
 */
@StudioMcpHttpTest
class TokenExchangeHttpTest {

  private static final String REJECTED_CHALLENGE =
      "Bearer error=\"invalid_token\", error_description=\"The access token is no longer"
          + " accepted by the authorization server\","
          + " error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\","
          + " resource_metadata=\""
          + TestEnvironment.RESOURCE_METADATA_URL
          + "\", scope=\"studio.read\"";

  /** Texts of the stub that belong to the authorization server and must never reach a client. */
  private static final List<String> ISSUER_TEXTS =
      List.of(
          "Client not allowed to exchange",
          "unauthorized_client",
          "Client is not within the token audience",
          "access_denied",
          "Requested audience not available",
          "invalid_request",
          "Invalid token",
          "Token is not active",
          "invalid_grant",
          "internal error",
          "this is not json");

  private static final String MISCONFIGURED_SENTENCE =
      "The server is not set up correctly. An operator has to check its log.";

  @LocalServerPort private int port;

  @Autowired private UpstreamTokenService upstreamTokens;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  private Reply probe(String token) {
    return client.callTool(token, ProbeToolConfiguration.PROBE_TOOL, Map.of("marker", "exchange"));
  }

  private static void assertNoIssuerText(Reply reply) {
    String everything = reply.body() + reply.headers().map();
    assertThat(everything).doesNotContain(ISSUER_TEXTS.toArray(String[]::new));
  }

  @Test
  void theExchangeRequestHasTheAgreedShape() {
    String subject = "x-shape";
    String token = issuer.mint(subject);
    Reply reply = probe(token);
    assertThat(reply.status()).isEqualTo(200);

    List<ExchangeRecord> records = issuer.exchangesOf(subject);
    assertThat(records).hasSize(1);
    ExchangeRecord record = records.get(0);
    assertThat(record.method()).isEqualTo("POST");
    assertThat(record.contentType()).isEqualTo("application/x-www-form-urlencoded");
    assertThat(record.clientAuthentication()).isEqualTo("basic");
    Map<String, String> expected = new LinkedHashMap<>();
    expected.put("audience", "fluxgate-studio-admin-api");
    expected.put("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange");
    expected.put("requested_token_type", "urn:ietf:params:oauth:token-type:access_token");
    expected.put("subject_token", "present");
    expected.put("subject_token_type", "urn:ietf:params:oauth:token-type:access_token");
    assertThat(record.parameters()).containsExactlyInAnyOrderEntriesOf(expected);
    assertThat(record.subjectTokenSha256()).isEqualTo(StubIssuer.sha256(token));
  }

  @Test
  void theToolGetsTheExchangedTokenAndNeverTheTokenOfTheCaller() {
    String subject = "x-upstream";
    String token = issuer.mint(subject);
    Reply reply = probe(token);
    assertThat(reply.structured().path("upstream").asString()).isEqualTo("GRANTED");
    String seen = reply.structured().path("upstreamTokenSha256").asString();
    assertThat(seen).isEqualTo(issuer.exchangesOf(subject).get(0).issuedTokenSha256());
    assertThat(seen).isNotEqualTo(StubIssuer.sha256(token));
    assertThat(reply.structured().path("callText").asString())
        .isEqualTo("ToolCall[subject=" + subject + "]");
    assertThat(reply.body().contains(token)).isFalse();
    assertThat(issuer.issuedTokens().stream().anyMatch(reply.body()::contains)).isFalse();
  }

  @Test
  void aSecondRequestWithTheSameTokenUsesTheKeptToken() {
    String subject = "x-cache";
    String token = issuer.mint(subject);
    Set<String> seen = new TreeSet<>();
    for (int i = 0; i < 5; i++) {
      seen.add(probe(token).structured().path("upstreamTokenSha256").asString());
    }
    assertThat(client.listTools(token).status()).isEqualTo(200);
    assertThat(client.discover(token).status()).isEqualTo(200);
    assertThat(issuer.exchangesOf(subject)).hasSize(1);
    assertThat(seen).hasSize(1);
    assertThat(upstreamTokens.keptKeys()).contains(StubIssuer.sha256(token));
  }

  @Test
  void twoTokensOfOneUserGiveTwoExchangesAndTwoUpstreamTokens() {
    String subject = "x-two-tokens";
    String first = issuer.mint(subject);
    String second = issuer.mint(subject);
    String firstSeen = probe(first).structured().path("upstreamTokenSha256").asString();
    String secondSeen = probe(second).structured().path("upstreamTokenSha256").asString();
    assertThat(probe(first).structured().path("upstreamTokenSha256").asString())
        .isEqualTo(firstSeen);
    List<ExchangeRecord> records = issuer.exchangesOf(subject);
    assertThat(records).hasSize(2);
    assertThat(firstSeen).isNotEqualTo(secondSeen);
    assertThat(records.get(0).subjectTokenSha256()).isEqualTo(StubIssuer.sha256(first));
    assertThat(records.get(0).issuedTokenSha256()).isEqualTo(firstSeen);
    assertThat(records.get(1).subjectTokenSha256()).isEqualTo(StubIssuer.sha256(second));
    assertThat(records.get(1).issuedTokenSha256()).isEqualTo(secondSeen);
  }

  @Test
  void aKeptTokenIsNotUsedBeyondTheLifetimeOfTheTokenOfTheCaller() throws Exception {
    String subject = "x-lifetime";
    String token = issuer.mint(issuer.token(subject).expiresIn(9));
    assertThat(probe(token).status()).isEqualTo(200);
    assertThat(probe(token).status()).isEqualTo(200);
    assertThat(issuer.exchangesOf(subject)).hasSize(1);
    Thread.sleep(4_600);
    assertThat(probe(token).status()).isEqualTo(200);
    assertThat(issuer.exchangesOf(subject)).hasSize(2);
  }

  @Test
  void requestsThatArriveTogetherWithOneTokenShareOneExchange() throws Exception {
    String subject = "x-single-flight";
    issuer.script(subject, Script.user().withDelay(Duration.ofMillis(700)));
    String token = issuer.mint(subject);
    int callers = 24;
    ExecutorService pool = Executors.newFixedThreadPool(callers);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Reply>> pending = new ArrayList<>();
      for (int i = 0; i < callers; i++) {
        Callable<Reply> call =
            () -> {
              start.await();
              return probe(token);
            };
        pending.add(pool.submit(call));
      }
      start.countDown();
      Set<String> seen = new TreeSet<>();
      for (Future<Reply> future : pending) {
        Reply reply = future.get(30, TimeUnit.SECONDS);
        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.structured().path("upstream").asString()).isEqualTo("GRANTED");
        seen.add(reply.structured().path("upstreamTokenSha256").asString());
      }
      assertThat(issuer.exchangesOf(subject)).hasSize(1);
      assertThat(seen).containsExactly(issuer.exchangesOf(subject).get(0).issuedTokenSha256());
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void aTokenThatTheIssuerRejectsIsAnswered401ForACallAListingAndADiscovery() {
    for (Mode mode : List.of(Mode.INVALID_TOKEN, Mode.INVALID_GRANT)) {
      String subject = "x-rejected-" + mode;
      issuer.script(subject, Script.of(mode));
      String token = issuer.mint(subject);
      int callsBefore = ProbeToolConfiguration.calls();
      for (Reply reply : List.of(probe(token), client.listTools(token), client.discover(token))) {
        assertThat(reply.status()).as(mode.name()).isEqualTo(401);
        assertThat(reply.body()).as(mode.name()).isEmpty();
        assertThat(reply.headerValues("WWW-Authenticate"))
            .as(mode.name())
            .containsExactly(REJECTED_CHALLENGE);
        assertThat(reply.headerValues("Set-Cookie")).as(mode.name()).isEmpty();
      }
      assertThat(ProbeToolConfiguration.calls()).as(mode.name()).isEqualTo(callsBefore);
      assertThat(issuer.exchangesOf(subject)).as("the rejection is remembered").hasSize(1);
    }
  }

  @Test
  void aRejectionOfOneTokenDoesNotTouchAnotherTokenOfTheSameUser() {
    String subject = "x-rejected-then-fine";
    issuer.script(subject, Script.of(Mode.INVALID_TOKEN));
    String rejected = issuer.mint(subject);
    assertThat(probe(rejected).status()).isEqualTo(401);
    issuer.script(subject, Script.user());
    assertThat(probe(rejected).status()).as("still remembered").isEqualTo(401);
    String fresh = issuer.mint(subject);
    Reply reply = probe(fresh);
    assertThat(reply.status()).isEqualTo(200);
    assertThat(reply.structured().path("upstream").asString()).isEqualTo("GRANTED");
  }

  @Test
  void aTokenWithAnotherRoleIsNeverHandedToAToolAndNeverKept() {
    Map<String, Script> scripts = new LinkedHashMap<>();
    scripts.put("x-role-admin", Script.user().withRoles("admin"));
    scripts.put("x-role-user-and-admin", Script.user().withRoles("user", "admin"));
    scripts.put("x-role-look-alike", Script.user().withRoles("user", "users"));
    scripts.forEach(
        (subject, script) -> {
          issuer.script(subject, script);
          String token = issuer.mint(subject);
          int callsBefore = ProbeToolConfiguration.calls();
          for (int attempt = 1; attempt <= 2; attempt++) {
            Reply reply = probe(token);
            assertThat(
                    ToolAssertions.assertToolError(reply, "backend_error")
                        .path("message")
                        .asString())
                .as(subject)
                .isEqualTo(MISCONFIGURED_SENTENCE);
            assertNoIssuerText(reply);
            assertThat(issuer.issuedTokens().stream().anyMatch(reply.body()::contains)).isFalse();
            assertThat(issuer.exchangesOf(subject)).as(subject).hasSize(attempt);
          }
          assertThat(ProbeToolConfiguration.calls())
              .as("the body of the tool never ran for " + subject)
              .isEqualTo(callsBefore);
          assertThat(upstreamTokens.keptKeys())
              .as(subject)
              .doesNotContain(StubIssuer.sha256(token));
          assertThat(client.listTools(token).status()).as(subject).isEqualTo(200);
        });
  }

  @Test
  void theRoleNameIsComparedWithoutCaseAndATokenWithoutRolesIsAccepted() {
    Map<String, Script> scripts = new LinkedHashMap<>();
    scripts.put("x-role-upper", Script.user().withRoles("USER"));
    scripts.put("x-role-none", Script.user().withoutRoles());
    scripts.put("x-role-empty", Script.user().withRoles());
    scripts.forEach(
        (subject, script) -> {
          issuer.script(subject, script);
          Reply reply = probe(issuer.mint(subject));
          assertThat(reply.structured().path("upstream").asString())
              .as(subject)
              .isEqualTo("GRANTED");
        });
  }

  @Test
  void anAnswerThatPointsToAMistakeInTheSetupIsReportedAsMisconfigured() {
    Map<String, Script> scripts = new LinkedHashMap<>();
    scripts.put("x-wrong-audience", Script.user().withAudience("some-other-api"));
    scripts.put("x-other-subject", Script.user().withSubject("somebody-else"));
    scripts.put("x-no-expiry", Script.user().withoutTokenExpiry());
    scripts.put("x-expired", Script.user().withLifetime(-120));
    scripts.put("x-rogue-key", Script.user().withKey("rogue"));
    scripts.put("x-unauthorized-client", Script.of(Mode.UNAUTHORIZED_CLIENT));
    scripts.put("x-client-not-in-audience", Script.of(Mode.CLIENT_NOT_IN_AUDIENCE));
    scripts.put("x-other-invalid-request", Script.of(Mode.OTHER_INVALID_REQUEST));
    scripts.put("x-garbage", Script.of(Mode.GARBAGE));
    scripts.put("x-no-token", Script.of(Mode.NO_TOKEN));
    scripts.put("x-oversized", Script.of(Mode.OVERSIZED));
    scripts.put("x-redirect", Script.of(Mode.REDIRECT));
    scripts.forEach(
        (subject, script) -> {
          issuer.script(subject, script);
          String token = issuer.mint(subject);
          int callsBefore = ProbeToolConfiguration.calls();
          Reply reply = probe(token);
          assertThat(
                  ToolAssertions.assertToolError(reply, "backend_error").path("message").asString())
              .as(subject)
              .isEqualTo(MISCONFIGURED_SENTENCE);
          assertThat(ProbeToolConfiguration.calls()).as(subject).isEqualTo(callsBefore);
          assertNoIssuerText(reply);
          assertThat(upstreamTokens.keptKeys())
              .as(subject)
              .doesNotContain(StubIssuer.sha256(token));
          assertThat(client.listTools(token).status()).as(subject).isEqualTo(200);
          assertThat(issuer.exchangesOf(subject)).as("no memory of a failure").hasSize(2);
        });
  }

  @Test
  void anIssuerThatDoesNotAnswerIsReportedAsUnavailable() {
    Map<String, Script> scripts = new LinkedHashMap<>();
    scripts.put("x-server-error", Script.of(Mode.SERVER_ERROR));
    scripts.put("x-connection-reset", Script.of(Mode.CONNECTION_RESET));
    scripts.put("x-throttled", Script.of(Mode.TOO_MANY_REQUESTS));
    scripts.put("x-slow", Script.user().withDelay(Duration.ofMillis(4_000)));
    scripts.forEach(
        (subject, script) -> {
          issuer.script(subject, script);
          String token = issuer.mint(subject);
          int callsBefore = ProbeToolConfiguration.calls();
          Reply reply = probe(token);
          assertThat(
                  ToolAssertions.assertToolError(reply, "backend_unavailable")
                      .path("message")
                      .asString())
              .as(subject)
              .isEqualTo(
                  "The sign in service is not available right now. Try again in a little while.");
          assertThat(ProbeToolConfiguration.calls()).as(subject).isEqualTo(callsBefore);
          assertNoIssuerText(reply);
          assertThat(upstreamTokens.keptKeys())
              .as(subject)
              .doesNotContain(StubIssuer.sha256(token));

          issuer.script(subject, Script.user());
          Reply later = probe(token);
          assertThat(later.structured().path("upstream").asString())
              .as(subject + " after the issuer is back")
              .isEqualTo("GRANTED");
        });
  }

  @Test
  void aTokenWhoseAudienceLacksThisClientIsRefusedByTheIssuerAndReportedAsMisconfigured() {
    String subject = "x-audience-without-client";
    String token = issuer.mint(issuer.token(subject).audience(TestEnvironment.PUBLIC_URL));
    Reply reply = probe(token);
    ToolAssertions.assertToolError(reply, "backend_error");
    assertNoIssuerText(reply);
  }

  @Test
  void noExchangeRunsForARequestThatIsRefused() {
    int before = issuer.exchanges().size();
    assertThat(probe(null).status()).isEqualTo(401);
    assertThat(probe("this-is-not-a-token").status()).isEqualTo(401);
    assertThat(probe(issuer.mint(issuer.token("x-no-scope").scope("other"))).status())
        .isEqualTo(403);
    assertThat(client.get("/actuator/health", Map.of()).status()).isEqualTo(200);
    assertThat(issuer.exchanges()).hasSize(before);
  }

  @Test
  void noExchangeRunsForARequestThatIsNoCallOfTheEndpoint() {
    String subject = "x-elsewhere";
    issuer.script(subject, Script.of(Mode.INVALID_TOKEN));
    Map<String, String> bearer = Map.of("Authorization", "Bearer " + issuer.mint(subject));
    assertThat(client.get("/actuator/health", bearer).status())
        .as("health does not depend on a token that the issuer rejects")
        .isEqualTo(200);
    for (String method : List.of("GET", "HEAD", "PUT", "PATCH", "DELETE", "OPTIONS")) {
      assertThat(client.send(method, "/mcp", bearer, (String) null).status())
          .as(method)
          .isNotEqualTo(401);
    }
    assertThat(issuer.exchangesOf(subject)).isEmpty();
  }

  @Test
  void anotherSpellingOfATokenIsRefusedWithoutAnExchange() {
    String subject = "x-spelling";
    issuer.script(subject, Script.of(Mode.INVALID_TOKEN));
    String token = issuer.mint(subject);
    assertThat(probe(token).status()).isEqualTo(401);
    int payload = token.indexOf('.') + 1;
    char last = token.charAt(token.length() - 1);
    Map<String, String> spellings = new LinkedHashMap<>();
    spellings.put("padding at the end", token + "==");
    spellings.put("a foreign character at the end", token + "~");
    spellings.put(
        "a foreign character in the payload",
        token.substring(0, payload + 2) + "~" + token.substring(payload + 2));
    spellings.put(
        "another value in the unused bits",
        token.substring(0, token.length() - 1) + (char) (last + 1));
    spellings.put("a fourth part", token + ".AA");
    spellings.forEach(
        (name, spelling) -> {
          Reply reply = probe(spelling);
          assertThat(reply.status()).as(name).isEqualTo(401);
          assertThat(reply.header("WWW-Authenticate"))
              .as(name)
              .contains("error_description=\"Malformed token\"");
        });
    assertThat(issuer.exchangesOf(subject)).hasSize(1);
  }
}
