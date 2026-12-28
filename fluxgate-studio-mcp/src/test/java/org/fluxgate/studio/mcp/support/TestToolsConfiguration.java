package org.fluxgate.studio.mcp.support;

import java.io.IOException;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicInteger;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.tool.Times;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Tools that exist only in tests and exercise the tool infrastructure through real HTTP. One takes
 * an argument of every kind, one returns results of any size, and one fails in every way a body can
 * fail. None of them calls the Admin API.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestToolsConfiguration {

  public static final String ARGUMENTS_TOOL = "test_arguments";
  public static final String LARGE_TOOL = "test_large";
  public static final String LARGE_PLAIN_TOOL = "test_large_plain";
  public static final String FAIL_TOOL = "test_fail";

  /** A text inside the provoked failures that must never show up in an answer. */
  public static final String FAILURE_MARKER = "provoked-failure-marker-9247";

  private static final AtomicInteger ARGUMENT_CALLS = new AtomicInteger();

  /** Number of calls that reached the body of the arguments tool. */
  public static int argumentCalls() {
    return ARGUMENT_CALLS.get();
  }

  private static ToolResult result(ObjectNode payload, Clock clock) {
    return new ToolResult(payload, ResultMeta.of("TEST none", clock.instant()), null);
  }

  @Bean
  ToolSpec testArgumentsToolSpec(Clock clock) {
    return ToolSpec.builder(ARGUMENTS_TOOL)
        .title("Test arguments")
        .description("Takes one argument of every kind and returns what the body got.")
        .argument(
            ArgumentSpec.string("needed", 16).required().description("A required short text."))
        .argument(ArgumentSpec.string("text", 8).description("An optional short text."))
        .argument(
            ArgumentSpec.string("code", 12)
                .pattern("^[A-Za-z0-9_-]{1,12}$", "must be 1 to 12 letters, digits or hyphens.")
                .description("An optional text with a pattern."))
        .argument(ArgumentSpec.integer("count", 1, 100).defaultValue(20).description("A number."))
        .argument(
            ArgumentSpec.integer("big", 0, Integer.MAX_VALUE)
                .defaultValue(0)
                .description("A number with the widest range."))
        .argument(ArgumentSpec.bool("flag").defaultValue(false).description("A switch."))
        .argument(
            ArgumentSpec.choice("window", "5m", "15m", "1h")
                .defaultValue("1h")
                .description("One of a few values."))
        .argument(ArgumentSpec.timestamp("from").description("A point in time."))
        .outputSchema(
            Schemas.object(
                Schemas.properties(
                    "needed", Schemas.string(null),
                    "text", Schemas.nullable(Schemas.string(null)),
                    "code", Schemas.nullable(Schemas.string(null)),
                    "count", Schemas.integer(null),
                    "big", Schemas.integer(null),
                    "flag", Schemas.bool(null),
                    "window", Schemas.choice(null, "5m", "15m", "1h"),
                    "from", Schemas.nullable(Schemas.timestamp(null)),
                    "provided", Schemas.array(null, Schemas.string(null)),
                    "meta", ResultMeta.schema()),
                "needed",
                "text",
                "code",
                "count",
                "big",
                "flag",
                "window",
                "from",
                "provided",
                "meta"))
        .body(call -> arguments(call, clock))
        .build();
  }

  private static ToolResult arguments(ToolCall call, Clock clock) {
    ARGUMENT_CALLS.incrementAndGet();
    ObjectNode payload = call.newPayload();
    payload.put("needed", call.arguments().text("needed"));
    payload.put("text", call.arguments().text("text"));
    payload.put("code", call.arguments().text("code"));
    payload.put("count", call.arguments().integer("count"));
    payload.put("big", call.arguments().integer("big"));
    payload.put("flag", call.arguments().flag("flag"));
    payload.put("window", call.arguments().text("window"));
    if (call.arguments().timestamp("from") == null) {
      payload.putNull("from");
    } else {
      payload.put("from", Times.iso(call.arguments().timestamp("from")));
    }
    ArrayNode provided = payload.putArray("provided");
    for (String name :
        new String[] {"needed", "text", "code", "count", "big", "flag", "window", "from"}) {
      if (call.arguments().provided(name)) {
        provided.add(name);
      }
    }
    return result(payload, clock);
  }

  @Bean
  ToolSpec testLargeToolSpec(Clock clock) {
    return ToolSpec.builder(LARGE_TOOL)
        .title("Test large list")
        .description("Returns a list with the asked number of elements of the asked size.")
        .argument(ArgumentSpec.integer("elements", 0, 5000).required().description("How many."))
        .argument(
            ArgumentSpec.integer("elementBytes", 1, 100000)
                .required()
                .description("How large each one is."))
        .outputSchema(
            Schemas.object(
                Schemas.properties(
                    "elements", Schemas.array(null, Schemas.string(null)),
                    "count", Schemas.integer(null),
                    "meta", ResultMeta.schema()),
                "elements",
                "count",
                "meta"))
        .mainList("elements")
        .body(
            call -> {
              ObjectNode payload = call.newPayload();
              ArrayNode elements = payload.putArray("elements");
              int count = call.arguments().integer("elements");
              int bytes = call.arguments().integer("elementBytes");
              for (int i = 0; i < count; i++) {
                String number = String.format("%05d", i);
                elements.add(number + "e".repeat(Math.max(0, bytes - number.length())));
              }
              payload.put("count", count);
              return result(payload, clock);
            })
        .build();
  }

  @Bean
  ToolSpec testLargePlainToolSpec(Clock clock) {
    return ToolSpec.builder(LARGE_PLAIN_TOOL)
        .title("Test large text")
        .description("Returns one text of the asked size and has no list that could be cut.")
        .argument(ArgumentSpec.integer("bytes", 1, 1000000).required().description("How large."))
        .outputSchema(
            Schemas.object(
                Schemas.properties("blob", Schemas.string(null), "meta", ResultMeta.schema()),
                "blob",
                "meta"))
        .body(
            call -> {
              ObjectNode payload = call.newPayload();
              payload.put("blob", "b".repeat(call.arguments().integer("bytes")));
              return result(payload, clock);
            })
        .build();
  }

  @Bean
  ToolSpec testFailToolSpec(Clock clock) {
    return ToolSpec.builder(FAIL_TOOL)
        .title("Test failures")
        .description("Fails inside its body in the asked way.")
        .argument(
            ArgumentSpec.choice(
                    "kind",
                    "runtime",
                    "checked",
                    "stack_overflow",
                    "linkage",
                    "assertion",
                    "tool_failure",
                    "no_result",
                    "extra_member",
                    "wrong_type",
                    "none")
                .required()
                .description("How to fail."))
        .outputSchema(
            Schemas.object(
                Schemas.properties("fine", Schemas.bool(null), "meta", ResultMeta.schema()),
                "fine",
                "meta"))
        .body(call -> fail(call, clock))
        .build();
  }

  private static ToolResult fail(ToolCall call, Clock clock) {
    ObjectNode payload = call.newPayload();
    switch (call.arguments().text("kind")) {
      case "runtime" -> throw new IllegalStateException(FAILURE_MARKER + " runtime");
      case "checked" -> sneak(new IOException(FAILURE_MARKER + " checked"));
      case "stack_overflow" -> recurse(0);
      case "linkage" -> throw new NoClassDefFoundError(FAILURE_MARKER + "/Missing");
      case "assertion" -> throw new AssertionError(FAILURE_MARKER + " assertion");
      case "tool_failure" -> throw ToolFailure.ruleNotFound();
      case "no_result" -> {
        return null;
      }
      case "extra_member" -> payload.put("fine", true).put("surprise", FAILURE_MARKER);
      case "wrong_type" -> payload.put("fine", FAILURE_MARKER);
      default -> payload.put("fine", true);
    }
    return result(payload, clock);
  }

  private static int recurse(int depth) {
    return recurse(depth + 1) + 1;
  }

  @SuppressWarnings("unchecked")
  private static <E extends Throwable> void sneak(Throwable failure) throws E {
    throw (E) failure;
  }
}
