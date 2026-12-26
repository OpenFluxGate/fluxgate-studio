package org.fluxgate.studio.mcp.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StubIssuer.ExchangeRecord;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/**
 * Many callers at the same time. Every answer must name the caller of its own request and the
 * upstream token that was exchanged for the token of that very request.
 */
@StudioMcpHttpTest
class CallerIsolationHttpTest {

  private static final int SUBJECTS = 4;
  private static final int TOKENS_PER_SUBJECT = 3;
  private static final int CALLS = 2_400;
  private static final int THREADS = 32;

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();

  private record Identity(String subject, String clientId, String token) {}

  @Test
  void interleavedCallsOfSeveralCallersNeverSeeEachOther() throws Exception {
    McpTestClient client = new McpTestClient(port);
    List<Identity> identities = new ArrayList<>();
    for (int s = 0; s < SUBJECTS; s++) {
      String subject = "isolation-user-" + s;
      for (int t = 0; t < TOKENS_PER_SUBJECT; t++) {
        String clientId = "client-" + s + "-" + t;
        String token = issuer.mint(issuer.token(subject).authorizedParty(clientId));
        identities.add(new Identity(subject, clientId, token));
      }
    }

    int callsBefore = ProbeToolConfiguration.calls();
    ProbeToolConfiguration.resetMaxInFlight();
    Map<String, Set<String>> upstreamSeenPerToken = new ConcurrentHashMap<>();
    AtomicInteger wrong = new AtomicInteger();
    AtomicInteger leaked = new AtomicInteger();
    List<String> firstProblems = Collections.synchronizedList(new ArrayList<>());
    ExecutorService pool = Executors.newFixedThreadPool(THREADS);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Integer>> pending = new ArrayList<>();
      for (int i = 0; i < CALLS; i++) {
        int number = i;
        Identity identity = identities.get(i % identities.size());
        Callable<Integer> call =
            () -> {
              start.await();
              String marker = "call-" + number;
              Reply reply =
                  client.callTool(
                      identity.token(),
                      ProbeToolConfiguration.PROBE_TOOL,
                      Map.of("marker", marker, "maxDelayMs", 6));
              JsonNode seen = reply.structured();
              boolean fits =
                  reply.status() == 200
                      && seen.path("callerPresent").asBoolean(false)
                      && identity.subject().equals(seen.path("subject").asString(""))
                      && identity.clientId().equals(seen.path("clientId").asString(""))
                      && marker.equals(seen.path("marker").asString(""))
                      && seen.path("stable").asBoolean(false)
                      && "GRANTED".equals(seen.path("upstream").asString(""));
              if (!fits) {
                wrong.incrementAndGet();
                if (firstProblems.size() < 5) {
                  firstProblems.add(
                      "call "
                          + number
                          + " status "
                          + reply.status()
                          + " for "
                          + identity.subject());
                }
              }
              if (reply.body().contains(identity.token())) {
                leaked.incrementAndGet();
              }
              upstreamSeenPerToken
                  .computeIfAbsent(identity.token(), ignored -> ConcurrentHashMap.newKeySet())
                  .add(seen.path("upstreamTokenSha256").asString(""));
              return reply.status();
            };
        pending.add(pool.submit(call));
      }
      start.countDown();
      for (Future<Integer> future : pending) {
        future.get(120, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }

    assertThat(firstProblems).isEmpty();
    assertThat(wrong).hasValue(0);
    assertThat(leaked).hasValue(0);
    assertThat(ProbeToolConfiguration.calls() - callsBefore).isEqualTo(CALLS);
    assertThat(ProbeToolConfiguration.maxInFlight()).isGreaterThan(1);

    Map<String, String> issuedPerToken = new HashMap<>();
    for (int s = 0; s < SUBJECTS; s++) {
      List<ExchangeRecord> records = issuer.exchangesOf("isolation-user-" + s);
      assertThat(records).as("one exchange per token").hasSize(TOKENS_PER_SUBJECT);
      for (ExchangeRecord record : records) {
        issuedPerToken.put(record.subjectTokenSha256(), record.issuedTokenSha256());
      }
    }
    Set<String> distinctUpstream = ConcurrentHashMap.newKeySet();
    for (Identity identity : identities) {
      Set<String> seen = upstreamSeenPerToken.get(identity.token());
      assertThat(seen)
          .as("every call of one token sees the upstream token exchanged for that token")
          .containsExactly(issuedPerToken.get(StubIssuer.sha256(identity.token())));
      distinctUpstream.addAll(seen);
    }
    assertThat(distinctUpstream).hasSize(SUBJECTS * TOKENS_PER_SUBJECT);
  }
}
