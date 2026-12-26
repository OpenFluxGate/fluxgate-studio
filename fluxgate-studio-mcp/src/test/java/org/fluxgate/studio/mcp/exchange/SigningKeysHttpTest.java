package org.fluxgate.studio.mcp.exchange;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StubIssuer.Script;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.convention.TestBean;

/**
 * What a caller sees when the signing keys cannot be fetched or come slowly. The keys of this
 * application follow a time that the test moves. Every test starts so much later than the one
 * before that no kept key is usable any more, which is the state after a start.
 */
@StudioMcpHttpTest
@ExtendWith(OutputCaptureExtension.class)
class SigningKeysHttpTest {

  private static final AtomicLong NANOS = new AtomicLong();

  @TestBean private SigningKeys signingKeys;

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private McpTestClient client;

  static SigningKeys signingKeys() {
    AuthorizationServerHttp http =
        new AuthorizationServerHttp(Duration.ofSeconds(2), Duration.ofSeconds(3));
    return new SigningKeys(TestEnvironment.issuer().jwkSetUri(), http, NANOS::get);
  }

  private static void pass(Duration time) {
    NANOS.addAndGet(time.toNanos());
  }

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
    pass(Duration.ofHours(2));
  }

  @AfterEach
  void theKeySetAddressIsFineAgain() {
    issuer.keySetFailing(false);
    issuer.keySetDelay(Duration.ZERO);
  }

  private Reply probe(String token) {
    return client.callTool(token, ProbeToolConfiguration.PROBE_TOOL, Map.of("marker", "keys"));
  }

  private static void assertTryLater(Reply reply) {
    assertThat(reply.status()).isEqualTo(503);
    assertThat(reply.header("Retry-After")).isEqualTo("5");
    assertThat(reply.body()).isEmpty();
    assertThat(reply.headerValues("WWW-Authenticate")).isEmpty();
    assertThat(reply.headerValues("Set-Cookie")).isEmpty();
    assertThat(reply.header("Content-Type")).isNull();
  }

  @Test
  void anUnknownKeyIsAnswered503DuringAnOutageAndWithTheChallengeAfterwards(CapturedOutput output) {
    String known = issuer.mint("keys-http-known");
    assertThat(probe(known).status()).isEqualTo(200);
    String unknown = issuer.mint(issuer.token("keys-http-unknown").key("unknown"));
    int callsBefore = ProbeToolConfiguration.calls();
    issuer.keySetFailing(true);
    pass(Duration.ofMinutes(6));
    assertTryLater(probe(unknown));
    assertTryLater(probe(unknown));
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
    for (String token : List.of(known, issuer.mint("keys-http-new-token"))) {
      assertThat(probe(token).structured().path("upstream").asString())
          .as("a token signed with a key that is already known keeps working")
          .isEqualTo("GRANTED");
    }

    issuer.keySetFailing(false);
    pass(Duration.ofSeconds(5));
    Reply afterwards = probe(unknown);
    assertThat(afterwards.status()).isEqualTo(401);
    assertThat(afterwards.header("WWW-Authenticate")).startsWith("Bearer error=\"invalid_token\"");
    assertThat(afterwards.header("Retry-After")).isNull();
    assertThat(afterwards.body()).isEmpty();

    String written = output.getAll();
    assertThat(written.lines().filter(line -> line.contains("signing keys")))
        .as("one line for the one failed fetch")
        .hasSize(1)
        .allMatch(line -> line.contains(" WARN "));
    assertThat(written.contains("\tat ")).as("a stack trace").isFalse();
    assertThat(written.contains(unknown) || written.contains(known)).as("a token").isFalse();
  }

  @Test
  void aServerThatNeverSawAKeyAnswers503AndIsHealthyAllTheSame() {
    issuer.keySetFailing(true);
    String token = issuer.mint("keys-http-start");
    assertTryLater(probe(token));
    assertTryLater(client.listTools(token));
    assertThat(probe(null).status()).isEqualTo(401);
    assertThat(client.get("/actuator/health", Map.of()).status()).isEqualTo(200);

    issuer.keySetFailing(false);
    pass(Duration.ofSeconds(5));
    assertThat(probe(token).status()).isEqualTo(200);
  }

  @Test
  void validCallersWhoArriveTogetherAreAllServedByOneSlowFetch() throws Exception {
    issuer.keySetDelay(Duration.ofSeconds(1));
    int fetchesBefore = issuer.keySetRequests();
    int callers = 20;
    ExecutorService pool = Executors.newFixedThreadPool(callers);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Reply>> pending = new ArrayList<>();
      for (int i = 0; i < callers; i++) {
        String token = issuer.mint("keys-http-together-" + i);
        pending.add(
            pool.submit(
                () -> {
                  start.await();
                  return probe(token);
                }));
      }
      start.countDown();
      for (Future<Reply> reply : pending) {
        assertThat(reply.get(30, TimeUnit.SECONDS).status()).isEqualTo(200);
      }
      assertThat(issuer.keySetRequests()).isEqualTo(fetchesBefore + 1);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void anOutageWhileTheExchangedTokenIsCheckedIsAToolErrorThatSaysTryLater() {
    String subject = "keys-http-exchanged";
    issuer.script(subject, Script.user().withKey("unknown"));
    assertThat(probe(issuer.mint("keys-http-first")).status()).isEqualTo(200);
    issuer.keySetFailing(true);
    pass(Duration.ofSeconds(5));
    ToolAssertions.assertToolError(probe(issuer.mint(subject)), "backend_unavailable");

    issuer.keySetFailing(false);
    pass(Duration.ofSeconds(5));
    ToolAssertions.assertToolError(probe(issuer.mint(subject)), "backend_error");
  }
}
