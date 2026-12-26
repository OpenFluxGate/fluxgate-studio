package org.fluxgate.studio.mcp.legacy;

import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.fluxgate.studio.mcp.tool.ToolOutcome;
import org.fluxgate.studio.mcp.tool.ToolRunner;
import org.fluxgate.studio.mcp.tool.ToolSpec;

/**
 * The tool specs in the types of the older protocol revisions. A tool is listed with the same name,
 * title, description, strict input schema, output schema and the same two annotations as on the
 * server of the current revision, and a call runs through the same runner. Only the label for the
 * call log differs.
 */
final class LegacyTools {

  private LegacyTools() {}

  /** Every spec as a tool of the server for older revisions, in the order of the names. */
  static List<SyncToolSpecification> specifications(Stream<ToolSpec> specs, ToolRunner runner) {
    Map<String, SyncToolSpecification> byName = new TreeMap<>();
    specs.forEach(
        spec -> {
          if (byName.put(spec.name(), specification(spec, runner)) != null) {
            throw new IllegalStateException("Two tools have the name " + spec.name());
          }
        });
    return List.copyOf(byName.values());
  }

  /** The definition with the strict input schema, which is what the list of tools shows. */
  static Tool definition(ToolSpec spec) {
    return Tool.builder(spec.name(), spec.inputSchema())
        .title(spec.title())
        .description(spec.description())
        .outputSchema(spec.publishedOutputSchema())
        .annotations(ToolAnnotations.builder().readOnlyHint(true).openWorldHint(false).build())
        .build();
  }

  /** The arguments go to the runner as they came. The runner checks them and never throws. */
  static SyncToolSpecification specification(ToolSpec spec, ToolRunner runner) {
    return new SyncToolSpecification(
        definition(spec),
        (transport, request) ->
            result(runner.run(spec, request.arguments(), transport, ToolRunner.GENERATION_LEGACY)));
  }

  /** A success carries the payload twice, as tree and as text. An error carries text only. */
  static CallToolResult result(ToolOutcome outcome) {
    CallToolResult.Builder builder = CallToolResult.builder().addTextContent(outcome.text());
    if (outcome.error()) {
      builder.isError(true);
    } else {
      builder.structuredContent(outcome.structured());
    }
    return builder.build();
  }
}
