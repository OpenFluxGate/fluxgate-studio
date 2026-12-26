package org.fluxgate.studio.mcp.tools.access;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.upstream.Fetched;
import org.fluxgate.studio.mcp.upstream.MeClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that tells a caller what it may read through this server. It reports the Studio roles
 * and menus of the exchanged token and the tools that work with these menus. It never reports an
 * account name or a display name.
 */
@Configuration(proxyBeanMethods = false)
public class GetAccessTool {

  static final String MENU_OVERVIEW = "overview";
  static final String MENU_RULES = "rules";

  static final String TITLE = "Show Studio access";

  static final String DESCRIPTION =
      "Reports what the signed in user may read in FluxGate Studio through this server: the Studio"
          + " roles, the Studio menus that are switched on for these roles, and the names of the"
          + " tools of this server that work with these menus. Takes no arguments. Call it first,"
          + " and again when another tool answers access_denied. The roles are the ones of the"
          + " restricted access that this server uses on behalf of the user, so they can be fewer"
          + " than the roles the user has in Studio itself. This server is read only: no tool"
          + " changes anything in Studio. The result holds no account name and no display name.";

  @Bean
  ToolSpec getAccessToolSpec(MeClient me) {
    return ToolSpec.builder(ToolNames.GET_ACCESS)
        .title(TITLE)
        .description(DESCRIPTION)
        .outputSchema(outputSchema())
        .body(call -> run(me, call))
        .build();
  }

  static Map<String, Object> outputSchema() {
    return Schemas.object(
        Schemas.properties(
            "roles",
            Schemas.array(
                "Studio roles as the Admin API reports them for the access this server uses.",
                Schemas.string(null)),
            "menus",
            Schemas.array(
                "Studio menus that are switched on for these roles.", Schemas.string(null)),
            "availableTools",
            Schemas.array(
                "Names of the tools of this server that work with these menus.",
                Schemas.string(null)),
            "readOnly",
            Schemas.bool("Always true. No tool of this server changes anything."),
            "meta",
            ResultMeta.schema()),
        "roles",
        "menus",
        "availableTools",
        "readOnly",
        "meta");
  }

  static ToolResult run(MeClient me, ToolCall call) {
    Fetched<MeClient.Access> fetched = me.me(call.upstreamToken());
    MeClient.Access access = fetched.value();
    ObjectNode payload = call.newPayload();
    ArrayNode roles = payload.putArray("roles");
    access.roles().forEach(roles::add);
    ArrayNode menus = payload.putArray("menus");
    access.menus().forEach(menus::add);
    ArrayNode tools = payload.putArray("availableTools");
    availableTools(access.menus()).forEach(tools::add);
    payload.put("readOnly", true);
    return fetched.result(payload);
  }

  /**
   * The tools that the menus allow. The access tool always works. The list of rule sets needs the
   * overview or the rules menu, traffic and the ranking need the overview menu, and the five rule
   * and policy tools need the rules menu.
   */
  static List<String> availableTools(List<String> menus) {
    boolean overview = menus.contains(MENU_OVERVIEW);
    boolean rules = menus.contains(MENU_RULES);
    List<String> tools = new ArrayList<>();
    tools.add(ToolNames.GET_ACCESS);
    if (overview || rules) {
      tools.add(ToolNames.LIST_RULE_SETS);
    }
    if (rules) {
      tools.add(ToolNames.LIST_RULES);
      tools.add(ToolNames.GET_RULE);
      tools.add(ToolNames.SIMULATE_RULE);
    }
    if (overview) {
      tools.add(ToolNames.GET_TRAFFIC);
      tools.add(ToolNames.LIST_TOP_REJECTED);
    }
    if (rules) {
      tools.add(ToolNames.GET_PUBLISHED_POLICY);
      tools.add(ToolNames.LIST_POLICY_HISTORY);
    }
    return tools;
  }
}
