package org.fluxgate.studio.mcp.modern;

import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.McpSchema.ToolAnnotations;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.fluxgate.studio.mcp.context.CallContext;
import org.fluxgate.studio.mcp.ops.ToolCallLog;
import org.fluxgate.studio.mcp.tool.ToolOutcome;
import org.fluxgate.studio.mcp.tool.ToolRunner;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The tools of the server for the protocol revision of 2026 07 28. Every tool spec bean of the
 * application is served, in the order of the names, and nothing else. The list shows each tool with
 * its strict input schema. For a call the protocol library gets the same tool with an open input
 * schema, so that it hands every call to the runner, which checks the arguments itself and answers
 * a violation in the error shape of this server. A bean of this type replaces the tool repository
 * of the starter.
 */
@Component
public final class ModernToolRepository implements McpSyncToolRepository {

  private final List<Tool> listed;
  private final Map<String, McpSyncTool> callable = new TreeMap<>();
  private final ToolCallLog callLog;

  public ModernToolRepository(
      ObjectProvider<ToolSpec> specs, ToolRunner runner, ToolCallLog callLog) {
    Map<String, Tool> definitions = new TreeMap<>();
    specs
        .orderedStream()
        .forEach(
            spec -> {
              if (definitions.put(spec.name(), definition(spec, spec.inputSchema())) != null) {
                throw new IllegalStateException("Two tools have the name " + spec.name());
              }
              callable.put(spec.name(), callable(spec, runner));
            });
    this.listed = List.copyOf(definitions.values());
    this.callLog = callLog;
  }

  /** The definition of a tool with the title and the two annotations that every tool carries. */
  static Tool definition(ToolSpec spec, Map<String, Object> inputSchema) {
    return Tool.builder(spec.name(), inputSchema)
        .title(spec.title())
        .description(spec.description())
        .outputSchema(spec.publishedOutputSchema())
        .annotations(ToolAnnotations.builder().readOnlyHint(true).openWorldHint(false).build())
        .build();
  }

  private static McpSyncTool callable(ToolSpec spec, ToolRunner runner) {
    return McpSyncTool.of(
        definition(spec, ToolSpec.openInputSchema()),
        (context, request) ->
            McpSyncResponse.result(
                result(
                    runner.run(
                        spec,
                        request.arguments(),
                        context.transportContext(),
                        ToolRunner.GENERATION_MODERN))));
  }

  /** A success carries the payload twice, as tree and as text. An error carries text only. */
  static CallToolResult result(ToolOutcome outcome) {
    CallToolResult.Builder builder =
        CallToolResult.builder().addContent(TextContent.builder(outcome.text()).build());
    if (outcome.error()) {
      builder.isError(true);
    } else {
      builder.structuredContent(outcome.structured());
    }
    return builder.build();
  }

  /** All tools fit on one page. A cursor can therefore only be one that this server never gave. */
  @Override
  public ToolsPage list(McpRequestContext context, String cursor) {
    if (cursor != null) {
      throw McpException.invalidParams("Unknown cursor");
    }
    return ToolsPage.of(listed);
  }

  /**
   * The protocol library asks this for the tool of a call and never for a listing. It answers a
   * name without a tool itself, so the line of such a call in the call log is written here.
   */
  @Override
  public McpSyncTool find(McpRequestContext context, String name) {
    if (name == null) {
      return null;
    }
    McpSyncTool tool = callable.get(name);
    if (tool == null) {
      callLog.recordUnknownTool(
          name,
          CallContext.caller(context.transportContext()).orElse(null),
          ToolRunner.GENERATION_MODERN);
    }
    return tool;
  }
}
