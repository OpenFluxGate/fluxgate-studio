package org.fluxgate.studio.mcp.support;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.fluxgate.studio.mcp.context.Caller;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A tool that exists only in tests. It reports what the body of a tool gets for a call, so that the
 * whole chain from the bearer token to the tool can be tested through real HTTP. It is a tool spec
 * like every product tool and therefore runs through the runner, on every server that serves tool
 * specs. The upstream token is reported as its SHA 256, never as text. The body is reached only
 * when the token exchange granted access, so the reported access is always the granted one.
 */
@TestConfiguration(proxyBeanMethods = false)
public class ProbeToolConfiguration {

  public static final String PROBE_TOOL = "platform_probe";

  /** A marker may be as long as a request body may be, for the tests of the request size. */
  static final int MARKER_MAX_LENGTH = 300_000;

  /** Longer markers are reported by their length and their first characters only. */
  static final int MARKER_SHOWN = 200;

  private static final AtomicInteger IN_FLIGHT = new AtomicInteger();
  private static final AtomicInteger MAX_IN_FLIGHT = new AtomicInteger();
  private static final AtomicInteger CALLS = new AtomicInteger();

  /** Highest number of probe calls that were running at the same moment. */
  public static int maxInFlight() {
    return MAX_IN_FLIGHT.get();
  }

  /** Starts a new measurement of the calls that run at the same moment. */
  public static void resetMaxInFlight() {
    MAX_IN_FLIGHT.set(0);
  }

  /** Number of probe calls that reached the body of the tool so far. */
  public static int calls() {
    return CALLS.get();
  }

  @Bean
  ToolSpec probeToolSpec(Clock clock) {
    return ToolSpec.builder(PROBE_TOOL)
        .title("Platform probe")
        .description("Reports the caller and the upstream access that the body of a tool gets.")
        .argument(
            ArgumentSpec.string("marker", MARKER_MAX_LENGTH)
                .description("A text that comes back in the result."))
        .argument(
            ArgumentSpec.integer("maxDelayMs", 0, 2000)
                .defaultValue(0)
                .description("Upper bound of a random pause inside the body."))
        .outputSchema(
            Schemas.object(
                Schemas.properties(
                    "callerPresent", Schemas.bool(null),
                    "subject", Schemas.string(null),
                    "clientId", Schemas.string(null),
                    "scopes", Schemas.array(null, Schemas.string(null)),
                    "expiresAt", Schemas.string(null),
                    "callerText", Schemas.string(null),
                    "upstream", Schemas.string(null),
                    "upstreamTokenSha256", Schemas.string(null),
                    "callText", Schemas.string(null),
                    "marker", Schemas.string(null),
                    "markerLength", Schemas.integer(null),
                    "stable", Schemas.bool(null),
                    "thread", Schemas.string(null),
                    "meta", ResultMeta.schema()),
                "callerPresent",
                "subject",
                "upstream",
                "upstreamTokenSha256",
                "marker",
                "markerLength",
                "stable",
                "meta"))
        .body(call -> probe(call, clock))
        .build();
  }

  private static ToolResult probe(ToolCall call, Clock clock) {
    CALLS.incrementAndGet();
    int running = IN_FLIGHT.incrementAndGet();
    MAX_IN_FLIGHT.accumulateAndGet(running, Math::max);
    try {
      List<String> before = seen(call);
      int bound = call.arguments().integer("maxDelayMs");
      if (bound > 0) {
        sleep(ThreadLocalRandom.current().nextInt(bound + 1));
      }
      Caller caller = call.caller();
      String marker = Objects.requireNonNullElse(call.arguments().text("marker"), "");
      ObjectNode payload = call.newPayload();
      payload.put("callerPresent", caller != null);
      payload.put("subject", caller.subject());
      payload.put("clientId", caller.clientId() == null ? "" : caller.clientId());
      ArrayNode scopes = payload.putArray("scopes");
      caller.scopes().stream().sorted().forEach(scopes::add);
      payload.put("expiresAt", String.valueOf(caller.expiresAt()));
      payload.put("callerText", String.valueOf(caller));
      payload.put("upstream", "GRANTED");
      payload.put("upstreamTokenSha256", StubIssuer.sha256(call.upstreamToken()));
      payload.put("callText", String.valueOf(call));
      payload.put(
          "marker", marker.length() <= MARKER_SHOWN ? marker : marker.substring(0, MARKER_SHOWN));
      payload.put("markerLength", marker.length());
      payload.put("stable", before.equals(seen(call)));
      payload.put("thread", Thread.currentThread().getName());
      return new ToolResult(payload, ResultMeta.of("TEST probe", clock.instant()), null);
    } finally {
      IN_FLIGHT.decrementAndGet();
    }
  }

  private static List<String> seen(ToolCall call) {
    return List.of(
        call.caller().subject(),
        String.valueOf(call.caller().clientId()),
        StubIssuer.sha256(call.upstreamToken()));
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
