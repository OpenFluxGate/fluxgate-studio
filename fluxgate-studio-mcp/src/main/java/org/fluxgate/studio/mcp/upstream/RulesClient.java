package org.fluxgate.studio.mcp.upstream;

import java.util.ArrayList;
import java.util.List;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * The three calls of the Admin API that read stored rules. They list a page of rules, fetch one
 * rule and ask for the estimate of a burst against one rule. Of every answer only the fields named
 * here are read. The version of a rule is read only for a prepared change, and the free form
 * attributes only when a caller asked for them. Names, labels, tags and the short words of a rule
 * are cleaned here. The two identifiers stay as the Admin API sent them, because the writer of a
 * result has to tell the reader when cleaning changed one.
 */
@Component
public final class RulesClient {

  /**
   * What the Admin API sends as available when its own arithmetic overflows. No burst comes near
   * this number, so it says that there is no limit and not how high the limit is.
   */
  private static final long NO_PRACTICAL_LIMIT = Long.MAX_VALUE;

  private final AdminApiHttp http;

  public RulesClient(AdminApiHttp http) {
    this.http = http;
  }

  /**
   * One limit of a stored rule. The label is null when the Admin API sent none. The quota period is
   * null unless the band is a calendar quota band.
   */
  public record Band(
      String label, long windowSeconds, long capacity, String algorithm, String quotaPeriod) {}

  /**
   * One stored rule. The rule set id is null when the Admin API sent none. The flag tells that the
   * rule has more tags than the list holds. The problems are the short words with which the Admin
   * API says why services refuse the rule. An older Admin API never sends any. The attributes are
   * the raw tree of the answer and null when they were not asked for. They must leave this server
   * only through the treatment for attributes.
   */
  public record Rule(
      String id,
      String ruleSetId,
      String name,
      boolean enabled,
      String scope,
      String keyStrategyId,
      String onLimitExceedPolicy,
      List<Band> bands,
      List<String> tags,
      boolean tagsTruncated,
      List<String> problems,
      JsonNode attributes) {

    public Rule {
      bands = List.copyOf(bands);
      tags = List.copyOf(tags);
      problems = List.copyOf(problems);
    }
  }

  /**
   * One stored rule together with what a prepared change is compared with later. The name is the
   * text of the Admin API as it came, and the version grows with every save.
   */
  public record VersionedRule(Rule rule, String storedName, long version) {}

  /** One page of stored rules with the paging values as the Admin API echoes them. */
  public record RulePage(List<Rule> rules, long page, long size, long totalRules) {

    public RulePage {
      rules = List.copyOf(rules);
    }
  }

  /**
   * What the estimate says about one band of the rule. The available and the remaining number are
   * null when the band has no practical limit.
   */
  public record SimulatedBand(
      String label,
      long windowSeconds,
      long capacity,
      String algorithm,
      Long available,
      long consumed,
      Long remaining,
      boolean exceeded) {}

  /**
   * The estimate of the Admin API for a burst against one stored rule. The remaining number is null
   * when no band of the rule has a practical limit.
   */
  public record Simulation(
      String ruleId,
      long requests,
      long seconds,
      boolean allowed,
      long consumed,
      Long remaining,
      List<SimulatedBand> bands) {

    public Simulation {
      bands = List.copyOf(bands);
    }
  }

  /**
   * Fetches one page of stored rules. Page and size are always sent, because without them the Admin
   * API answers with every rule as a plain array. A null rule set id lists the rules of every rule
   * set.
   */
  public Fetched<RulePage> rules(
      String token, String ruleSetId, int page, int size, boolean withAttributes) {
    return http.send(
            AdminApiHttp.call(AdminEndpoint.RULES)
                .query("ruleSetId", ruleSetId)
                .query("page", page)
                .query("size", size),
            token)
        .map(root -> page(root, withAttributes));
  }

  /** Fetches one stored rule by its id. A null rule set id leaves the choice to the Admin API. */
  public Fetched<Rule> rule(String token, String ruleId, String ruleSetId, boolean withAttributes) {
    return http.send(
            AdminApiHttp.call(AdminEndpoint.RULE).id(ruleId).query("ruleSetId", ruleSetId), token)
        .map(root -> rule(root, withAttributes));
  }

  /** Fetches one stored rule of a rule set as the start of a prepared change. */
  public Fetched<VersionedRule> versionedRule(String token, String ruleId, String ruleSetId) {
    return http.send(
            AdminApiHttp.call(AdminEndpoint.RULE).id(ruleId).query("ruleSetId", ruleSetId), token)
        .map(
            root ->
                new VersionedRule(
                    rule(root, false),
                    UpstreamJson.text(root, "name"),
                    UpstreamJson.integer(root, "version")));
  }

  /** Asks for the estimate of a burst of requests that is spread over a number of seconds. */
  public Fetched<Simulation> simulate(
      String token, String ruleId, String ruleSetId, int requests, int seconds) {
    return http.send(
            AdminApiHttp.call(AdminEndpoint.SIMULATE)
                .id(ruleId)
                .query("ruleSetId", ruleSetId)
                .body(
                    JsonNodeFactory.instance
                        .objectNode()
                        .put("requests", requests)
                        .put("seconds", seconds)),
            token)
        .map(RulesClient::simulation);
  }

  // The page envelope is the only shape that counts. A plain array is an answer without paging.
  private static RulePage page(JsonNode root, boolean withAttributes) {
    JsonNode envelope = UpstreamJson.rootObject(root, "rules page");
    List<Rule> rules = new ArrayList<>();
    for (JsonNode element : UpstreamJson.array(envelope, "content")) {
      rules.add(rule(element, withAttributes));
    }
    return new RulePage(
        rules,
        UpstreamJson.integer(envelope, "page"),
        UpstreamJson.integer(envelope, "size"),
        UpstreamJson.integer(envelope, "totalElements"));
  }

  // The allow list of a rule. Every field that is not read here stays behind.
  private static Rule rule(JsonNode node, boolean withAttributes) {
    JsonNode rule = UpstreamJson.rootObject(node, "rule");
    List<Band> bands = new ArrayList<>();
    for (JsonNode band : UpstreamJson.array(rule, "bands")) {
      bands.add(
          new Band(
              TextSanitizer.label(UpstreamJson.optionalText(band, "label")),
              UpstreamJson.integer(band, "windowSeconds"),
              UpstreamJson.integer(band, "capacity"),
              TextSanitizer.tag(UpstreamJson.text(band, "algorithm")),
              TextSanitizer.tag(UpstreamJson.optionalText(band, "quotaPeriod"))));
    }
    List<String> tags = UpstreamJson.texts(rule, "tags");
    return new Rule(
        UpstreamJson.text(rule, "id"),
        UpstreamJson.optionalText(rule, "ruleSetId"),
        TextSanitizer.name(UpstreamJson.text(rule, "name")),
        UpstreamJson.bool(rule, "enabled"),
        TextSanitizer.tag(UpstreamJson.text(rule, "scope")),
        TextSanitizer.keyStrategyId(UpstreamJson.text(rule, "keyStrategyId")),
        TextSanitizer.tag(UpstreamJson.text(rule, "onLimitExceedPolicy")),
        bands,
        TextSanitizer.tags(tags),
        tags.size() > TextSanitizer.MAX_TAGS,
        TextSanitizer.tags(UpstreamJson.optionalTexts(rule, "problems")),
        withAttributes ? UpstreamJson.object(rule, "attributes") : null);
  }

  // The allow list of an estimate. The rule set is not part of the answer.
  private static Simulation simulation(JsonNode root) {
    JsonNode answer = UpstreamJson.rootObject(root, "simulation");
    List<SimulatedBand> bands = new ArrayList<>();
    for (JsonNode band : UpstreamJson.array(answer, "bands")) {
      bands.add(simulatedBand(band));
    }
    boolean anyLimit = bands.stream().anyMatch(band -> band.available() != null);
    long remaining = UpstreamJson.integer(answer, "remaining");
    return new Simulation(
        UpstreamJson.text(answer, "ruleId"),
        UpstreamJson.integer(answer, "requests"),
        UpstreamJson.integer(answer, "seconds"),
        UpstreamJson.bool(answer, "allowed"),
        UpstreamJson.integer(answer, "consumed"),
        anyLimit ? remaining : null,
        bands);
  }

  private static SimulatedBand simulatedBand(JsonNode band) {
    long available = UpstreamJson.integer(band, "available");
    long remaining = UpstreamJson.integer(band, "remaining");
    boolean limited = available != NO_PRACTICAL_LIMIT;
    return new SimulatedBand(
        TextSanitizer.label(UpstreamJson.optionalText(band, "label")),
        UpstreamJson.integer(band, "windowSeconds"),
        UpstreamJson.integer(band, "capacity"),
        TextSanitizer.tag(UpstreamJson.text(band, "algorithm")),
        limited ? available : null,
        UpstreamJson.integer(band, "consumed"),
        limited ? remaining : null,
        UpstreamJson.bool(band, "exceeded"));
  }
}
