package org.fluxgate.studio.mcp.modern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.modern.JsonRpc.JSONRPCRequest;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.McpSchema.MetaKeys;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.modern.server.McpTransportResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.ToolsFeature;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import org.fluxgate.studio.mcp.context.CallContext;
import org.fluxgate.studio.mcp.context.Caller;
import org.fluxgate.studio.mcp.ops.CallRateLimiter;
import org.fluxgate.studio.mcp.ops.ToolCallLog;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.tool.ToolRunner;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

/**
 * How tool spec beans become the tools of the server for the current protocol revision. The list
 * shows the strict schema, the callable tool has the open one, and two beans with one name stop the
 * start of the application.
 */
@ExtendWith(OutputCaptureExtension.class)
class ModernToolRepositoryTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-25T07:20:47Z"), ZoneOffset.UTC);

  private static ToolSpec spec(String name) {
    return ToolSpec.builder(name)
        .title("Title of " + name)
        .description("Description of " + name)
        .argument(ArgumentSpec.string("ruleId", 128).required().description("The rule."))
        .outputSchema(
            Schemas.object(
                Schemas.properties("fine", Schemas.bool(null), "meta", ResultMeta.schema()),
                "fine",
                "meta"))
        .body(call -> null)
        .build();
  }

  private static ModernToolRepository repository(ToolSpec... specs) {
    DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
    for (int i = 0; i < specs.length; i++) {
      beans.registerSingleton("spec" + i, specs[i]);
    }
    ToolCallLog callLog = new ToolCallLog();
    ToolRunner runner = new ToolRunner(JSON, 32_768, new CallRateLimiter(30, CLOCK), callLog);
    return new ModernToolRepository(beans.getBeanProvider(ToolSpec.class), runner, callLog);
  }

  @Test
  void everySpecBeanIsListedInTheOrderOfTheNamesWithItsStrictSchema() {
    ToolSpec alpha = spec("alpha_tool");
    ModernToolRepository repository = repository(spec("zeta_tool"), alpha, spec("middle_tool"));

    ToolsPage page = repository.list(null, null);

    assertThat(page.nextCursor()).isNull();
    assertThat(page.tools())
        .extracting(Tool::name)
        .containsExactly("alpha_tool", "middle_tool", "zeta_tool");
    Tool listed = page.tools().get(0);
    assertThat(listed.title()).isEqualTo("Title of alpha_tool");
    assertThat(listed.description()).isEqualTo("Description of alpha_tool");
    assertThat(listed.inputSchema()).containsEntry("additionalProperties", false);
    assertThat(listed.inputSchema()).containsKeys("properties", "required");
    assertThat(listed.outputSchema()).isEqualTo(alpha.publishedOutputSchema());
    assertThat(listed.annotations().readOnlyHint()).isTrue();
    assertThat(listed.annotations().openWorldHint()).isFalse();
    assertThat(listed.annotations().destructiveHint()).isNull();
    assertThat(listed.annotations().idempotentHint()).isNull();
    assertThat(listed.annotations().title()).isNull();
  }

  @Test
  void theCallableToolHasTheOpenSchemaSoThatTheRunnerChecksTheArguments() {
    ToolSpec alpha = spec("alpha_tool");
    ModernToolRepository repository = repository(alpha);

    McpSyncTool callable = repository.find(null, "alpha_tool");

    assertThat(callable.definition().name()).isEqualTo("alpha_tool");
    assertThat(callable.definition().inputSchema()).isEqualTo(Map.of("type", "object"));
    assertThat(callable.definition().outputSchema()).isEqualTo(alpha.publishedOutputSchema());
    assertThat(callable.definition().annotations().readOnlyHint()).isTrue();
    assertThat(repository.find(null, null)).isNull();
  }

  @Test
  void aNameWithoutAToolIsAnsweredByTheLibraryAndWrittenToTheCallLog(CapturedOutput output) {
    McpServer server =
        McpServer.builder()
            .serverInfo(Implementation.builder("unit", "1").build())
            .feature(ToolsFeature.ofSync(repository(spec("alpha_tool"))))
            .build();
    Map<String, Object> meta =
        Map.of(MetaKeys.PROTOCOL_VERSION, "2026-07-28", MetaKeys.CLIENT_CAPABILITIES, Map.of());
    McpTransportContext context =
        CallContext.of(new Caller("subject-1", "client-1", Set.of(), Instant.EPOCH), null);

    McpTransportResponse answer =
        server
            .handleBlocking(
                context,
                new JSONRPCRequest("tools/call", 1, Map.of("name", "other_tool", "_meta", meta)))
            .block();

    assertThat(((McpTransportResponse.Error) answer).response().error().message())
        .isEqualTo("Unknown tool: other_tool");
    assertThat(output.getAll())
        .containsOnlyOnce(
            "tool=unknown subject=\"subject-1\" client=\"client-1\" generation=modern"
                + " outcome=unknown_tool durationMs=0 resultBytes=0"
                + " arguments={name=\"other_tool\"}");
  }

  @Test
  void aCursorIsRefusedBecauseThereIsOnlyOnePage() {
    ModernToolRepository repository = repository(spec("alpha_tool"));

    assertThatThrownBy(() -> repository.list(null, "page-two"))
        .isInstanceOf(McpException.class)
        .hasMessageContaining("Unknown cursor");
  }

  @Test
  void twoSpecsWithOneNameStopTheStart() {
    assertThatThrownBy(() -> repository(spec("alpha_tool"), spec("alpha_tool")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Two tools have the name alpha_tool");
  }

  @Test
  void anApplicationWithoutSpecsServesAnEmptyList() {
    assertThat(repository().list(null, null).tools()).isEmpty();
  }

  @Test
  void anErrorOfTheRunnerBecomesATextOnlyErrorResult() {
    ToolRunner runner =
        new ToolRunner(JSON, 32_768, new CallRateLimiter(30, CLOCK), new ToolCallLog());

    CallToolResult result =
        ModernToolRepository.result(
            runner.run(
                spec("alpha_tool"),
                Map.of(),
                CallContext.of(null, null),
                ToolRunner.GENERATION_MODERN));

    assertThat(result.isError()).isTrue();
    assertThat(result.structuredContent()).isNull();
    assertThat(result.content()).hasSize(1);
    assertThat(((TextContent) result.content().get(0)).text())
        .isEqualTo(
            "{\"error\":{\"code\":\"backend_error\",\"message\":\"The server could not complete"
                + " the request.\"}}");
  }
}
