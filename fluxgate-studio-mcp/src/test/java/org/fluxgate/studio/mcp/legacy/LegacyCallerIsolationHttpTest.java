package org.fluxgate.studio.mcp.legacy;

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
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubAdminApi.Recorded;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StubIssuer.ExchangeRecord;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Many callers at the same time on the path of the older protocol revisions. Half of the calls ask
 * what the body of a tool gets, the other half go through to the Admin API, where every subject has
 * an answer of its own. Every answer must belong to the caller of its own request, and the Admin
 * API must have seen nothing but the token that was exchanged for the token of that request.
 */
@StudioMcpHttpTest
class LegacyCallerIsolationHttpTest {

  private static final int TOKENS_PER_SUBJECT = 3;
  private static final int CALLS = 2_400;
  private static final int THREADS = 32;

  /** What the Admin API answers for each subject, and what the access tool makes of it. */
  private static final List<String> FIXTURES =
      List.of(
          "me.user",
          "me.admin",
          "menu-gate.1-overview-off.me.user",
          "menu-gate.3-both-off.me.user");

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();

  private record Identity(String subject, int subjectIndex, String clientId, String token) {}

  private static String subject(int index) {
    return "legacy-isolation-user-" + index;
  }

  // The part of an access result that differs from subject to subject.
  private static String shape(JsonNode payload) {
    return payload.path("roles") + " " + payload.path("menus") + payload.path("availableTools");
  }

  @Test
  void interleavedCallsOfSeveralCallersNeverSeeEachOther() throws Exception {
    LegacyTestClient client = new LegacyTestClient(port);
    List<Identity> identities = new ArrayList<>();
    List<String> expectedShapes = new ArrayList<>();
    for (int s = 0; s < FIXTURES.size(); s++) {
      adminApi.subject(subject(s)).serve(FIXTURES.get(s));
      for (int t = 0; t < TOKENS_PER_SUBJECT; t++) {
        String clientId = "legacy-client-" + s + "-" + t;
        String token = issuer.mint(issuer.token(subject(s)).authorizedParty(clientId));
        identities.add(new Identity(subject(s), s, clientId, token));
      }
      String first = identities.get(s * TOKENS_PER_SUBJECT).token();
      Reply alone = client.callTool(first, ToolNames.GET_ACCESS, Map.of());
      expectedShapes.add(shape(client.assertSuccess(first, ToolNames.GET_ACCESS, alone)));
    }
    assertThat(expectedShapes).as("every subject has an answer of its own").doesNotHaveDuplicates();

    int probeCallsBefore = ProbeToolConfiguration.calls();
    ProbeToolConfiguration.resetMaxInFlight();
    Map<String, Integer> upstreamBefore = new HashMap<>();
    for (int s = 0; s < FIXTURES.size(); s++) {
      upstreamBefore.put(subject(s), adminApi.requestsOf(subject(s)).size());
    }
    Map<String, Set<String>> upstreamSeenPerToken = new ConcurrentHashMap<>();
    Map<String, AtomicInteger> accessCallsPerToken = new ConcurrentHashMap<>();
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
        boolean upstream = (i / identities.size()) % 2 == 1;
        Callable<Integer> call =
            () -> {
              start.await();
              String marker = "legacy-call-" + number;
              ObjectNode request =
                  upstream
                      ? LegacyTestClient.callRequest(ToolNames.GET_ACCESS, null)
                      : LegacyTestClient.callRequest(
                          ProbeToolConfiguration.PROBE_TOOL,
                          LegacyTestClient.JSON
                              .createObjectNode()
                              .put("marker", marker)
                              .put("maxDelayMs", 6));
              Reply reply = client.post(identity.token(), request.toString());
              JsonNode seen = reply.structured();
              boolean fits =
                  reply.status() == 200
                      && !reply.toolError()
                      && reply.json().path("id").asLong(-1) == request.path("id").asLong()
                      && reply.text().equals(seen.toString());
              if (upstream) {
                fits = fits && expectedShapes.get(identity.subjectIndex()).equals(shape(seen));
                accessCallsPerToken
                    .computeIfAbsent(identity.token(), ignored -> new AtomicInteger())
                    .incrementAndGet();
              } else {
                fits =
                    fits
                        && seen.path("callerPresent").asBoolean(false)
                        && identity.subject().equals(seen.path("subject").asString(""))
                        && identity.clientId().equals(seen.path("clientId").asString(""))
                        && marker.equals(seen.path("marker").asString(""))
                        && seen.path("stable").asBoolean(false)
                        && "GRANTED".equals(seen.path("upstream").asString(""));
                upstreamSeenPerToken
                    .computeIfAbsent(identity.token(), ignored -> ConcurrentHashMap.newKeySet())
                    .add(seen.path("upstreamTokenSha256").asString(""));
              }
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
    assertThat(ProbeToolConfiguration.calls() - probeCallsBefore).isEqualTo(CALLS / 2);
    assertThat(ProbeToolConfiguration.maxInFlight()).isGreaterThan(1);

    Map<String, String> issuedPerToken = new HashMap<>();
    for (int s = 0; s < FIXTURES.size(); s++) {
      List<ExchangeRecord> records = issuer.exchangesOf(subject(s));
      assertThat(records).as("one exchange per token").hasSize(TOKENS_PER_SUBJECT);
      for (ExchangeRecord record : records) {
        issuedPerToken.put(record.subjectTokenSha256(), record.issuedTokenSha256());
      }
    }
    Set<String> distinctUpstream = ConcurrentHashMap.newKeySet();
    for (Identity identity : identities) {
      String issued = issuedPerToken.get(StubIssuer.sha256(identity.token()));
      assertThat(upstreamSeenPerToken.get(identity.token()))
          .as("every call of one token sees the upstream token exchanged for that token")
          .containsExactly(issued);
      distinctUpstream.add(issued);
    }
    assertThat(distinctUpstream).hasSize(FIXTURES.size() * TOKENS_PER_SUBJECT);

    int upstreamRequests = 0;
    for (int s = 0; s < FIXTURES.size(); s++) {
      String subject = subject(s);
      List<Recorded> all = adminApi.requestsOf(subject);
      List<Recorded> during = all.subList(upstreamBefore.get(subject), all.size());
      Map<String, Integer> seenPerBearer = new HashMap<>();
      for (Recorded request : during) {
        assertThat(request.path()).isEqualTo("/api/me");
        seenPerBearer.merge(request.bearerSha256(), 1, Integer::sum);
      }
      Map<String, Integer> expectedPerBearer = new HashMap<>();
      for (Identity identity : identities) {
        if (identity.subject().equals(subject)) {
          expectedPerBearer.put(
              issuedPerToken.get(StubIssuer.sha256(identity.token())),
              accessCallsPerToken.get(identity.token()).get());
        }
      }
      assertThat(seenPerBearer)
          .as("the Admin API saw only the exchanged tokens of %s, once per call", subject)
          .containsExactlyInAnyOrderEntriesOf(expectedPerBearer);
      upstreamRequests += during.size();
    }
    assertThat(upstreamRequests)
        .as("every second round of calls went upstream")
        .isEqualTo(CALLS / 2);
  }
}
