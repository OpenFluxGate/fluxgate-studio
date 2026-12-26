package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.fluxgate.studio.mcp.context.CallContext;
import org.fluxgate.studio.mcp.context.Caller;
import org.fluxgate.studio.mcp.context.UpstreamAccess;
import org.fluxgate.studio.mcp.ops.CallRateLimiter;
import org.fluxgate.studio.mcp.ops.ToolCallLog;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.tool.ToolOutcome;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolRunner;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * How tool specs become the tools of the server for older protocol revisions, without a server
 * around them. The definition shows what the spec says with the strict schema, a call goes through
 * the runner under the label of the older revisions, and the outcome of the runner becomes a result
 * in the types of these revisions.
 */
@ExtendWith(OutputCaptureExtension.class)
class LegacyToolsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant NOW = Instant.parse("2026-12-25T07:20:47.629954710Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String UPSTREAM = "upstream-value-that-must-stay-inside";

  private final List<String> seen = new ArrayList<>();

  private ToolSpec spec(String name) {
    return ToolSpec.builder(name)
        .title("Title of " + name)
        .description("Description of " + name)
        .argument(ArgumentSpec.string("ruleId", 128).required().description("The rule."))
        .argument(ArgumentSpec.integer("count", 1, 100).defaultValue(20).description("How many."))
        .outputSchema(
            Schemas.object(
                Schemas.properties(
                    "ruleId", Schemas.string(null),
                    "count", Schemas.integer(null),
                    "subject", Schemas.string(null),
                    "meta", ResultMeta.schema()),
                "ruleId",
                "meta"))
        .body(
            call -> {
              seen.add(name);
              ObjectNode payload = call.newPayload();
              payload.put("ruleId", call.arguments().text("ruleId"));
              payload.put("count", call.arguments().integer("count"));
              payload.put("subject", call.caller().subject());
              return new ToolResult(payload, ResultMeta.of("GET /api/unit", NOW), 200);
            })
        .build();
  }

  private static ToolRunner runner(int callsPerMinute) {
    return new ToolRunner(
        JSON, 32_768, new CallRateLimiter(callsPerMinute, CLOCK), new ToolCallLog());
  }

  private static McpTransportContext granted(String subject) {
    return CallContext.of(
        new Caller(subject, "client-1", Set.of("studio.read"), NOW.plusSeconds(60)),
        UpstreamAccess.granted(UPSTREAM));
  }

  private static String onlyText(CallToolResult result) {
    assertThat(result.content()).hasSize(1);
    assertThat(result.content().get(0)).isInstanceOf(TextContent.class);
    TextContent block = (TextContent) result.content().get(0);
    assertThat(block.annotations()).isNull();
    assertThat(block.meta()).isNull();
    return block.text();
  }

  @Test
  void theDefinitionShowsWhatTheSpecSaysWithTheStrictSchemaAndTwoAnnotations() {
    ToolSpec spec = spec("alpha_tool");

    Tool definition = LegacyTools.definition(spec);

    assertThat(definition.name()).isEqualTo("alpha_tool");
    assertThat(definition.title()).isEqualTo("Title of alpha_tool");
    assertThat(definition.description()).isEqualTo("Description of alpha_tool");
    assertThat(definition.inputSchema()).isEqualTo(spec.inputSchema());
    assertThat(definition.inputSchema()).containsEntry("additionalProperties", false);
    assertThat(definition.inputSchema()).containsEntry("required", List.of("ruleId"));
    assertThat(definition.inputSchema()).isNotEqualTo(ToolSpec.openInputSchema());
    assertThat(definition.outputSchema()).isEqualTo(spec.publishedOutputSchema());
    assertThat(definition.meta()).isNull();
    assertThat(definition.icons()).isNull();
    assertThat(definition.annotations().readOnlyHint()).isTrue();
    assertThat(definition.annotations().openWorldHint()).isFalse();
    assertThat(definition.annotations().destructiveHint()).isNull();
    assertThat(definition.annotations().idempotentHint()).isNull();
    assertThat(definition.annotations().title()).isNull();
    assertThat(definition.annotations().returnDirect()).isNull();
    JsonNode annotations = JSON.valueToTree(definition.annotations());
    assertThat(annotations)
        .isEqualTo(JSON.readTree("{\"readOnlyHint\":true,\"openWorldHint\":false}"));
    assertThat(JSON.valueToTree(definition).propertyNames())
        .containsExactlyInAnyOrder(
            "name", "title", "description", "inputSchema", "outputSchema", "annotations");
  }

  @Test
  void everySpecBecomesOneToolInTheOrderOfTheNames() {
    ToolRunner runner = runner(30);

    List<SyncToolSpecification> tools =
        LegacyTools.specifications(
            Stream.of(spec("zeta_tool"), spec("alpha_tool"), spec("middle_tool")), runner);

    assertThat(tools)
        .extracting(tool -> tool.tool().name())
        .containsExactly("alpha_tool", "middle_tool", "zeta_tool");
    assertThat(tools).allSatisfy(tool -> assertThat(tool.callHandler()).isNotNull());
    assertThat(LegacyTools.specifications(Stream.empty(), runner)).isEmpty();
    assertThatThrownBy(() -> tools.add(tools.get(0)))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void twoSpecsWithOneNameStopTheStart() {
    assertThatThrownBy(
            () ->
                LegacyTools.specifications(
                    Stream.of(spec("alpha_tool"), spec("beta_tool"), spec("alpha_tool")),
                    runner(30)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Two tools have the name alpha_tool");
  }

  @Test
  void aCallRunsItsOwnSpecThroughTheRunnerUnderTheLabelOfTheOlderRevisions(CapturedOutput output) {
    List<SyncToolSpecification> tools =
        LegacyTools.specifications(Stream.of(spec("zeta_tool"), spec("alpha_tool")), runner(30));
    Map<String, Object> arguments = new LinkedHashMap<>();
    arguments.put("ruleId", "rule-7");
    arguments.put("count", 3);

    CallToolResult result =
        tools
            .get(1)
            .callHandler()
            .apply(granted("subject-a"), new CallToolRequest("zeta_tool", arguments, null));

    assertThat(seen).containsExactly("zeta_tool");
    assertThat(result.isError()).isFalse();
    String text = onlyText(result);
    assertThat(text)
        .isEqualTo(
            "{\"ruleId\":\"rule-7\",\"count\":3,\"subject\":\"subject-a\",\"meta\":{\"source\":"
                + "\"GET /api/unit\",\"fetchedAt\":\"2026-12-25T07:20:47.629Z\","
                + "\"truncated\":false}}");
    assertThat(result.structuredContent()).isInstanceOf(ObjectNode.class);
    assertThat(result.structuredContent().toString()).isEqualTo(text);
    assertThat(result.meta()).isNull();
    assertThat(text).doesNotContain(UPSTREAM);
    assertThat(output.getAll())
        .contains(
            "tool=zeta_tool subject=\"subject-a\" client=\"client-1\" generation=legacy"
                + " outcome=ok upstreamStatus=200");
    assertThat(output.getAll()).doesNotContain("generation=modern", UPSTREAM);
  }

  @Test
  void theRunnerAndNotTheHandlerJudgesTheArguments(CapturedOutput output) {
    SyncToolSpecification tool = LegacyTools.specification(spec("alpha_tool"), runner(30));
    Map<String, Map<String, Object>> violations = new LinkedHashMap<>();
    violations.put("surprise", Map.of("ruleId", "r", "surprise", 1));
    violations.put("ruleId", Map.of("count", 2));
    violations.put("count", Map.of("ruleId", "r", "count", new BigInteger("18446744073709551621")));

    violations.forEach(
        (argument, sent) -> {
          CallToolResult result =
              tool.callHandler()
                  .apply(granted("subject-b"), new CallToolRequest("alpha_tool", sent, null));

          assertThat(result.isError()).as(argument).isTrue();
          assertThat(result.structuredContent()).as(argument).isNull();
          ObjectNode error = (ObjectNode) JSON.readTree(onlyText(result)).path("error");
          assertThat(error.path("code").asString()).isEqualTo("invalid_argument");
          assertThat(error.path("argument").asString()).isEqualTo(argument);
        });
    CallToolResult withoutArguments =
        tool.callHandler()
            .apply(granted("subject-b"), new CallToolRequest("alpha_tool", null, null));

    assertThat(withoutArguments.isError()).isTrue();
    assertThat(JSON.readTree(onlyText(withoutArguments)).path("error").path("argument").asString())
        .isEqualTo("ruleId");
    assertThat(seen).isEmpty();
    assertThat(output.getAll()).contains("generation=legacy outcome=invalid_argument");
  }

  @Test
  void aCallWithoutACallerAndACallAboveTheLimitAreAnsweredByTheRunner() {
    SyncToolSpecification tool = LegacyTools.specification(spec("alpha_tool"), runner(1));
    CallToolRequest request = new CallToolRequest("alpha_tool", Map.of("ruleId", "r"), null);

    CallToolResult nobody = tool.callHandler().apply(McpTransportContext.EMPTY, request);
    CallToolResult first = tool.callHandler().apply(granted("subject-c"), request);
    CallToolResult second = tool.callHandler().apply(granted("subject-c"), request);

    assertThat(nobody.isError()).isTrue();
    assertThat(JSON.readTree(onlyText(nobody)).path("error").path("code").asString())
        .isEqualTo("backend_error");
    assertThat(first.isError()).isFalse();
    assertThat(second.isError()).isTrue();
    assertThat(second.structuredContent()).isNull();
    assertThat(JSON.readTree(onlyText(second)).path("error").path("code").asString())
        .isEqualTo("rate_limited");
    assertThat(seen).containsExactly("alpha_tool");
  }

  @Test
  void aSuccessCarriesThePayloadAsTreeAndAsText() {
    ObjectNode payload = JSON.createObjectNode().put("fine", true);

    CallToolResult result =
        LegacyTools.result(new ToolOutcome(false, ToolOutcome.OK, "{\"fine\":true}", payload));

    assertThat(result.isError()).isFalse();
    assertThat(result.structuredContent()).isSameAs(payload);
    assertThat(onlyText(result)).isEqualTo("{\"fine\":true}");
    assertThat(result.meta()).isNull();
    assertThat(JSON.valueToTree(result).propertyNames())
        .containsExactlyInAnyOrder("content", "isError", "structuredContent");
  }

  @Test
  void anErrorCarriesTheTextOnly() {
    String text = "{\"error\":{\"code\":\"not_found\",\"message\":\"There is no such rule.\"}}";

    CallToolResult result = LegacyTools.result(new ToolOutcome(true, "not_found", text, null));

    assertThat(result.isError()).isTrue();
    assertThat(result.structuredContent()).isNull();
    assertThat(onlyText(result)).isEqualTo(text);
    assertThat(result.meta()).isNull();
    assertThat(JSON.valueToTree(result).propertyNames())
        .containsExactlyInAnyOrder("content", "isError");
  }
}
