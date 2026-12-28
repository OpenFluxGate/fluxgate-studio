package org.fluxgate.studio.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.common.McpTransportContext;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fluxgate.studio.mcp.context.CallContext;
import org.fluxgate.studio.mcp.context.Caller;
import org.fluxgate.studio.mcp.context.UpstreamAccess;
import org.fluxgate.studio.mcp.ops.CallRateLimiter;
import org.fluxgate.studio.mcp.ops.ToolCallLog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The runner without any server around it. It is called the way a server of any protocol revision
 * calls it, with a spec, a raw argument map, a transport context and a label.
 */
@ExtendWith(OutputCaptureExtension.class)
class ToolRunnerTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant NOW = Instant.parse("2026-12-25T07:20:47.629954710Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String TOKEN = "upstream-token-that-must-stay-inside";
  private static final String MARKER = "runner-test-marker-4410";
  private static final int LIMIT = 600;

  private final List<String> steps = new ArrayList<>();
  private ToolRunner runner;

  @BeforeEach
  void setUp() {
    runner = new ToolRunner(JSON, LIMIT, new CallRateLimiter(3, CLOCK), new ToolCallLog());
  }

  private static McpTransportContext granted(String subject) {
    return CallContext.of(
        new Caller(subject, "client-1", Set.of("studio.read"), NOW.plusSeconds(60)),
        UpstreamAccess.granted(TOKEN));
  }

  private static McpTransportContext failed(String subject, UpstreamAccess.FailureKind kind) {
    return CallContext.of(
        new Caller(subject, "client-1", Set.of("studio.read"), NOW.plusSeconds(60)),
        UpstreamAccess.failed(kind));
  }

  private ToolSpec spec(ToolSpec.Body body) {
    return ToolSpec.builder("unit_tool")
        .title("Unit tool")
        .description("A tool for the tests of the runner.")
        .argument(ArgumentSpec.integer("count", 0, 50).defaultValue(1).description("How many."))
        .outputSchema(
            Schemas.object(
                Schemas.properties(
                    "items", Schemas.array(null, Schemas.string(null)),
                    "subject", Schemas.string(null),
                    "meta", ResultMeta.schema()),
                "items",
                "meta"))
        .mainList("items")
        .body(
            call -> {
              steps.add("body");
              return body.run(call);
            })
        .build();
  }

  private ToolResult items(ToolCall call) {
    ObjectNode payload = call.newPayload();
    ArrayNode items = payload.putArray("items");
    for (int i = 0; i < call.arguments().integer("count"); i++) {
      items.add("item-" + String.format("%02d", i) + "-" + "x".repeat(40));
    }
    payload.put("subject", call.caller().subject());
    return new ToolResult(payload, ResultMeta.of("GET /api/unit", NOW), 200);
  }

  private static JsonNode error(ToolOutcome outcome, String code) {
    assertThat(outcome.error()).isTrue();
    assertThat(outcome.structured()).isNull();
    assertThat(outcome.code()).isEqualTo(code);
    JsonNode root = JSON.readTree(outcome.text());
    assertThat(root.propertyNames()).containsExactly("error");
    assertThat(root.path("error").path("code").asString()).isEqualTo(code);
    assertThat(outcome.text()).doesNotContain(TOKEN, MARKER, "Exception", "java.", "org.fluxgate");
    return root.path("error");
  }

  @Test
  void aSuccessCarriesThePayloadAsTreeAndAsTheSameJsonTextWithTheOriginBlock() {
    ToolOutcome outcome =
        runner.run(spec(this::items), Map.of("count", 2), granted("s-ok"), "modern");

    assertThat(outcome.error()).isFalse();
    assertThat(outcome.code()).isEqualTo("ok");
    assertThat(outcome.text()).isEqualTo(outcome.structured().toString());
    assertThat(outcome.structured().path("items")).hasSize(2);
    assertThat(outcome.structured().path("subject").asString()).isEqualTo("s-ok");
    assertThat(outcome.structured().path("meta").toString())
        .isEqualTo(
            "{\"source\":\"GET /api/unit\",\"fetchedAt\":\"2026-12-25T07:20:47.629Z\","
                + "\"truncated\":false}");
    assertThat(outcome.text()).doesNotContain(TOKEN);
  }

  @Test
  void aCallWithoutACallerIsRefusedBeforeAnythingElseAndIsNotCounted(CapturedOutput output) {
    ToolSpec spec = spec(this::items);
    for (int i = 0; i < 5; i++) {
      ToolOutcome outcome =
          runner.run(spec, Map.of("nope", 1), McpTransportContext.EMPTY, "modern");
      assertThat(error(outcome, "backend_error").path("message").asString())
          .isEqualTo("The server could not complete the request.");
    }
    assertThat(steps).isEmpty();
    assertThat(output.getAll()).contains("was called without an authenticated caller");
    assertThat(output.getAll()).contains("tool=unit_tool subject=none client=none");
  }

  @Test
  void theRateLimitComesBeforeTheCheckOfTheArguments() {
    ToolSpec spec = spec(this::items);
    for (int i = 0; i < 3; i++) {
      JsonNode error =
          error(
              runner.run(spec, Map.of("nope", 1), granted("s-rate"), "modern"), "invalid_argument");
      assertThat(error.path("argument").asString()).isEqualTo("nope");
    }
    JsonNode limited =
        error(runner.run(spec, Map.of("nope", 1), granted("s-rate"), "modern"), "rate_limited");
    assertThat(limited.path("retryAfterSeconds").asInt()).isEqualTo(60);
    assertThat(limited.propertyNames()).containsExactly("code", "message", "retryAfterSeconds");
    assertThat(error(runner.run(spec, Map.of(), granted("s-rate"), "modern"), "rate_limited"))
        .isNotNull();
    assertThat(runner.run(spec, Map.of(), granted("s-other"), "modern").error()).isFalse();
    assertThat(steps).containsExactly("body");
  }

  @Test
  void theArgumentsAreCheckedBeforeTheUpstreamAccess() {
    ToolSpec spec = spec(this::items);
    McpTransportContext unavailable = failed("s-order", UpstreamAccess.FailureKind.UNAVAILABLE);

    JsonNode invalid =
        error(runner.run(spec, Map.of("count", 99), unavailable, "modern"), "invalid_argument");
    assertThat(invalid.path("argument").asString()).isEqualTo("count");
    assertThat(invalid.path("message").asString())
        .isEqualTo("count must be an integer between 0 and 50.");
    assertThat(invalid.propertyNames()).containsExactly("code", "message", "argument");

    JsonNode unavailableError =
        error(runner.run(spec, Map.of(), unavailable, "modern"), "backend_unavailable");
    assertThat(unavailableError.path("message").asString())
        .isEqualTo("The sign in service is not available right now. Try again in a little while.");
    assertThat(unavailableError.propertyNames()).containsExactly("code", "message");
    assertThat(steps).isEmpty();
  }

  @Test
  void aFailedExchangeNeverReachesTheBody(CapturedOutput output) {
    ToolSpec spec = spec(this::items);
    JsonNode misconfigured =
        error(
            runner.run(
                spec, null, failed("s-setup", UpstreamAccess.FailureKind.MISCONFIGURED), "modern"),
            "backend_error");
    assertThat(misconfigured.path("message").asString())
        .isEqualTo("The server is not set up correctly. An operator has to check its log.");

    McpTransportContext noAccess =
        CallContext.of(new Caller("s-none", null, Set.of(), NOW.plusSeconds(60)), null);
    JsonNode missing = error(runner.run(spec, null, noAccess, "modern"), "backend_error");
    assertThat(missing.path("message").asString())
        .isEqualTo("The server could not complete the request.");
    assertThat(steps).isEmpty();
    assertThat(output.getAll()).contains("without an outcome of the token exchange");
  }

  @Test
  void aFailureOfTheBodyKeepsItsCodeAndItsUpstreamStatusGoesToTheCallLog(CapturedOutput output) {
    ToolSpec spec =
        spec(
            call -> {
              throw ToolFailure.ruleNotFound().withUpstreamStatus(404);
            });
    JsonNode error = error(runner.run(spec, null, granted("s-404"), "legacy"), "not_found");
    assertThat(error.path("message").asString())
        .isEqualTo("No rule with this id. Check ruleId and ruleSetId.");
    assertThat(output.getAll())
        .contains(
            "tool=unit_tool subject=\"s-404\" client=\"client-1\" generation=legacy"
                + " outcome=not_found upstreamStatus=404 durationMs=");
  }

  @Test
  void whateverTheBodyThrowsBecomesTheSameErrorAndIsLoggedWithItsCause(CapturedOutput output) {
    List<ToolSpec.Body> bodies =
        List.of(
            call -> {
              throw new IllegalStateException(MARKER + " runtime");
            },
            call -> sneak(new IOException(MARKER + " checked")),
            call -> {
              throw new NoClassDefFoundError(MARKER + "/Missing");
            },
            call -> {
              throw new AssertionError(MARKER + " assertion");
            },
            call -> {
              throw new StackOverflowError(MARKER + " overflow");
            },
            call -> items(call).withMeta(meta -> null),
            call -> null);
    int number = 0;
    for (ToolSpec.Body body : bodies) {
      ToolOutcome outcome = runner.run(spec(body), null, granted("s-boom-" + number++), "modern");
      assertThat(error(outcome, "backend_error").path("message").asString())
          .isEqualTo("The server could not complete the request.");
    }
    assertThat(output.getAll())
        .contains("Tool unit_tool failed in a way this server did not expect")
        .contains(MARKER + " runtime", MARKER + " checked", MARKER + " assertion")
        .contains("java.lang.NoClassDefFoundError", "java.lang.StackOverflowError");
    assertThat(steps).hasSize(bodies.size());
  }

  @Test
  void aResultAboveTheLimitLosesElementsFromTheEndOfItsMainList() {
    ToolOutcome small =
        runner.run(spec(this::items), Map.of("count", 5), granted("s-fit"), "modern");
    assertThat(small.structured().path("items")).hasSize(5);
    assertThat(small.structured().path("meta").path("truncated").asBoolean()).isFalse();

    ToolOutcome large =
        runner.run(spec(this::items), Map.of("count", 50), granted("s-cut"), "modern");
    assertThat(large.error()).isFalse();
    JsonNode items = large.structured().path("items");
    assertThat(large.structured().path("meta").path("truncated").asBoolean()).isTrue();
    assertThat(items.size()).isBetween(1, 49);
    assertThat(items.get(0).asString()).startsWith("item-00-");
    assertThat(items.get(items.size() - 1).asString())
        .startsWith("item-" + String.format("%02d", items.size() - 1));
    assertThat(large.text()).isEqualTo(large.structured().toString());
    assertThat(large.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
        .isLessThanOrEqualTo(LIMIT);

    // One element more would no longer fit, so nothing was dropped without need.
    ObjectNode oneMore = large.structured().deepCopy();
    ((ArrayNode) oneMore.path("items")).add("item-" + "x".repeat(43));
    assertThat(oneMore.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
        .isGreaterThan(LIMIT);
  }

  @Test
  void aResultThatIsTooLargeWithoutItsListIsAnError() {
    ToolSpec.Body heavy =
        call -> {
          ToolResult result = items(call);
          result.payload().put("subject", "s".repeat(LIMIT));
          return result;
        };
    JsonNode error =
        error(
            runner.run(spec(heavy), Map.of("count", 3), granted("s-heavy"), "modern"),
            "backend_error");
    assertThat(error.path("message").asString())
        .isEqualTo("The result is larger than the configured limit.");

    ToolSpec.Body emptyList =
        call -> {
          ToolResult result = items(call);
          result.payload().put("subject", "s".repeat(LIMIT));
          return result;
        };
    assertThat(
            error(
                    runner.run(spec(emptyList), Map.of("count", 0), granted("s-empty"), "modern"),
                    "backend_error")
                .path("message")
                .asString())
        .isEqualTo("The result is larger than the configured limit.");
  }

  @Test
  void aToolCanSayWhatHelpsWhenItsResultIsTooLarge() {
    ToolSpec.Body heavy =
        call -> {
          ToolResult result = items(call);
          result.payload().put("subject", "s".repeat(LIMIT));
          return result;
        };
    ToolSpec plain = spec(heavy);
    ToolSpec helpful =
        ToolSpec.builder(plain.name())
            .title(plain.title())
            .description(plain.description())
            .argument(plain.arguments().get(0))
            .outputSchema(plain.outputSchema())
            .tooLargeHint("Ask for less.")
            .body(plain.body())
            .build();

    assertThat(
            error(runner.run(helpful, null, granted("s-hint"), "modern"), "backend_error")
                .path("message")
                .asString())
        .isEqualTo("The result is larger than the configured limit. Ask for less.");
  }

  @Test
  void aListCanBeCutDownToNothingWhenTheRestFits() {
    ToolSpec.Body wide =
        call -> {
          ObjectNode payload = call.newPayload();
          payload.putArray("items").add("w".repeat(LIMIT)).add("second");
          return new ToolResult(payload, ResultMeta.of("GET /api/unit", NOW), 200);
        };
    ToolOutcome outcome = runner.run(spec(wide), null, granted("s-wide"), "modern");
    assertThat(outcome.error()).isFalse();
    assertThat(outcome.structured().path("items")).isEmpty();
    assertThat(outcome.structured().path("meta").path("truncated").asBoolean()).isTrue();
  }

  @Test
  void aPayloadThatBreaksItsOwnSchemaNeverLeavesTheServer(CapturedOutput output) {
    ToolSpec.Body extra =
        call -> {
          ToolResult result = items(call);
          result.payload().put("sur\nprise", MARKER);
          return result;
        };
    assertThat(
            error(runner.run(spec(extra), null, granted("s-schema"), "modern"), "backend_error")
                .path("message")
                .asString())
        .isEqualTo("The server could not complete the request.");
    assertThat(output.getAll())
        .as("the name of the member is cleaned before it is written to the log")
        .contains("The payload does not follow the output schema")
        .contains("sur prise")
        .doesNotContain("sur\nprise");
  }

  @Test
  void theTruncatedFlagAndTheRangeOfTheBodyAreKept() {
    ToolSpec.Body ranged =
        call ->
            items(call)
                .withMeta(
                    meta -> meta.withTruncated(true).withRange(NOW.minusSeconds(3600), NOW, "1h"));
    ToolSpec spec =
        ToolSpec.builder("unit_range")
            .title("Unit range")
            .description("A tool with a time range.")
            .argument(ArgumentSpec.integer("count", 0, 50).defaultValue(1).description("How many."))
            .outputSchema(
                Schemas.object(
                    Schemas.properties(
                        "items", Schemas.array(null, Schemas.string(null)),
                        "subject", Schemas.string(null),
                        "meta", ResultMeta.schemaWithRange("The range that was used.")),
                    "items",
                    "meta"))
            .body(ranged)
            .build();
    ToolOutcome outcome = runner.run(spec, null, granted("s-range"), "modern");
    assertThat(outcome.error()).isFalse();
    assertThat(outcome.structured().path("meta").toString())
        .isEqualTo(
            "{\"source\":\"GET /api/unit\",\"fetchedAt\":\"2026-12-25T07:20:47.629Z\","
                + "\"truncated\":true,\"range\":{\"from\":\"2026-12-25T06:20:47.629Z\","
                + "\"to\":\"2026-12-25T07:20:47.629Z\",\"window\":\"1h\"}}");

    ToolSpec.Body absolute =
        call -> items(call).withMeta(meta -> meta.withRange(NOW.minusSeconds(60), NOW, null));
    ToolOutcome withoutWindow =
        runner.run(
            ToolSpec.builder("unit_range")
                .title("Unit range")
                .description("A tool with a time range.")
                .argument(
                    ArgumentSpec.integer("count", 0, 50).defaultValue(1).description("How many."))
                .outputSchema(spec.outputSchema())
                .body(absolute)
                .build(),
            null,
            granted("s-range-2"),
            "modern");
    assertThat(withoutWindow.structured().path("meta").path("range").propertyNames())
        .containsExactly("from", "to");
  }

  @SuppressWarnings("unchecked")
  private static <E extends Throwable> ToolResult sneak(Throwable failure) throws E {
    throw (E) failure;
  }
}
