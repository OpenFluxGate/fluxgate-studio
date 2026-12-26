package org.fluxgate.studio.mcp.upstream;

import java.util.ArrayList;
import java.util.List;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Tools that exist only in tests and reach the Admin API through the base client. One calls any of
 * the nine endpoints, so that the mapping of upstream outcomes can be tested for every kind of
 * endpoint before the product tools exist. The other returns the text fields of one rule after the
 * treatment for operator text. They live in this package because only this package can start a
 * call.
 */
@TestConfiguration(proxyBeanMethods = false)
public class UpstreamTestTools {

  public static final String UPSTREAM_TOOL = "test_upstream";
  public static final String RULE_TEXT_TOOL = "test_rule_text";

  @Bean
  ToolSpec testUpstreamToolSpec(AdminApiHttp http) {
    List<String> names = new ArrayList<>();
    for (AdminEndpoint endpoint : AdminEndpoint.values()) {
      names.add(endpoint.name());
    }
    return ToolSpec.builder(UPSTREAM_TOOL)
        .title("Test upstream call")
        .description("Calls one endpoint of the Admin API and tells what kind of JSON came back.")
        .argument(
            ArgumentSpec.choice("endpoint", names.toArray(String[]::new))
                .required()
                .description("The endpoint to call."))
        .argument(ArgumentSpec.string("id", 128).description("The identifier inside the path."))
        .argument(ArgumentSpec.string("filter", 128).description("Sent as the query value q."))
        .outputSchema(
            Schemas.object(
                Schemas.properties(
                    "json", Schemas.choice(null, "object", "array", "other"),
                    "meta", ResultMeta.schema()),
                "json",
                "meta"))
        .body(call -> upstream(http, call))
        .build();
  }

  private static ToolResult upstream(AdminApiHttp http, ToolCall call) {
    AdminEndpoint endpoint = AdminEndpoint.valueOf(call.arguments().text("endpoint"));
    AdminApiHttp.Call request = AdminApiHttp.call(endpoint);
    if (call.arguments().text("id") != null) {
      request.id(call.arguments().text("id"));
    }
    request.query("q", call.arguments().text("filter"));
    if (endpoint.method().equals("POST")) {
      request.body(call.newPayload().put("requests", 1).put("seconds", 1));
    }
    Fetched<JsonNode> fetched = http.send(request, call.upstreamToken());
    ObjectNode payload = call.newPayload();
    JsonNode json = fetched.value();
    payload.put("json", json.isObject() ? "object" : json.isArray() ? "array" : "other");
    return fetched.result(payload);
  }

  @Bean
  ToolSpec testRuleTextToolSpec(AdminApiHttp http) {
    return ToolSpec.builder(RULE_TEXT_TOOL)
        .title("Test rule text")
        .description("Returns the text fields of one rule after the treatment for operator text.")
        .argument(
            ArgumentSpec.string("ruleId", 128)
                .pattern("^[A-Za-z0-9_-]{1,128}$", "must be letters, digits or hyphens.")
                .required()
                .description("The rule."))
        .outputSchema(
            Schemas.object(
                Schemas.properties(
                    "id", Schemas.string(null),
                    "ruleSetId", Schemas.string(null),
                    "idSanitized", Schemas.bool(null),
                    "name", Schemas.string(null),
                    "keyStrategyId", Schemas.string(null),
                    "labels", Schemas.array(null, Schemas.string(null)),
                    "tags", Schemas.array(null, Schemas.string(null)),
                    "attributes", Schemas.freeObject(null),
                    "attributesTruncated", Schemas.bool(null),
                    "meta", ResultMeta.schema()),
                "id",
                "ruleSetId",
                "name",
                "keyStrategyId",
                "labels",
                "tags",
                "attributes",
                "meta"))
        .body(call -> ruleText(http, call))
        .build();
  }

  private static ToolResult ruleText(AdminApiHttp http, ToolCall call) {
    Fetched<JsonNode> fetched =
        http.send(
            AdminApiHttp.call(AdminEndpoint.RULE).id(call.arguments().text("ruleId")),
            call.upstreamToken());
    Fetched<ObjectNode> mapped =
        fetched.map(
            root -> {
              JsonNode rule = UpstreamJson.rootObject(root, "rule");
              ObjectNode payload = call.newPayload();
              TextSanitizer.putIdentifier(payload, "id", UpstreamJson.text(rule, "id"));
              TextSanitizer.putIdentifier(
                  payload, "ruleSetId", UpstreamJson.text(rule, "ruleSetId"));
              payload.put("name", TextSanitizer.name(UpstreamJson.text(rule, "name")));
              payload.put(
                  "keyStrategyId",
                  TextSanitizer.keyStrategyId(UpstreamJson.text(rule, "keyStrategyId")));
              ArrayNode labels = payload.putArray("labels");
              for (JsonNode band : UpstreamJson.array(rule, "bands")) {
                labels.add(TextSanitizer.label(UpstreamJson.optionalText(band, "label")));
              }
              ArrayNode tags = payload.putArray("tags");
              TextSanitizer.tags(UpstreamJson.texts(rule, "tags")).forEach(tags::add);
              TextSanitizer.putAttributes(payload, UpstreamJson.object(rule, "attributes"));
              return payload;
            });
    return mapped.result(mapped.value());
  }
}
