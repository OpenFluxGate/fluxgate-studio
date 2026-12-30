package org.fluxgate.studio.mcp.upstream;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.fluxgate.studio.mcp.tool.ToolErrorCode;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The two calls of the Admin API about published policies. The Admin API answers them with the
 * stored snapshot itself, which also holds the allow and deny lists, the publisher, storage ids,
 * check values and the reason a publisher typed for a counter reset. Of a snapshot only the fields
 * named in this class are read, so nothing else can travel on.
 */
@Component
public final class PolicyClient {

  /** The largest number of code points of a counter epoch that is passed on. */
  public static final int COUNTER_EPOCH_LIMIT = 64;

  /** The largest number of entries of one kind of condition that is passed on. */
  public static final int MAX_CONDITIONS = 32;

  private static final Pattern PUBLISHABLE = Pattern.compile("[A-Za-z0-9_.-]+");

  /** The zone in which FluxGate counts a calendar quota when the publication names none. */
  private static final String DEFAULT_ZONE = "UTC";

  private final AdminApiHttp http;

  public PolicyClient(AdminApiHttp http) {
    this.http = http;
  }

  /**
   * What may be told about one published revision. The counter epoch is cleaned text and the time
   * is in the output form. The flag tells that the publication reset the counters. The rollback
   * target is the revision that a rollback copied, and null for every other publication.
   */
  public record Revision(
      long revision,
      String counterEpoch,
      String publishedAt,
      int ruleCount,
      boolean countersReset,
      Long rollbackTarget) {}

  /**
   * One limit of a published rule. Every text is cleaned. Label and algorithm are null when the
   * publication did not carry them. The quota period and its zone are null unless the band is a
   * calendar quota.
   */
  public record Band(
      String label,
      long windowSeconds,
      long capacity,
      String algorithm,
      String quotaPeriod,
      String quotaZone) {}

  /**
   * What a request must be like for a rule to count it, as cleaned text. Of the headers only the
   * names are read, because the value that a rule asks for can be a secret. The flag tells that
   * entries were left out.
   */
  public record Conditions(
      List<String> methods,
      List<String> pathPatterns,
      List<String> excludePathPatterns,
      List<String> headers,
      boolean truncated) {

    public Conditions {
      methods = List.copyOf(methods);
      pathPatterns = List.copyOf(pathPatterns);
      excludePathPatterns = List.copyOf(excludePathPatterns);
      headers = List.copyOf(headers);
    }
  }

  /**
   * One rule as it was published. The id is the text of the Admin API as it came, every other text
   * is cleaned. The name and the switch are null when the publication did not carry them. The
   * conditions are null when the rule counts every request.
   */
  public record Rule(
      String id,
      String name,
      Boolean enabled,
      String scope,
      String keyStrategyId,
      String onLimitExceedPolicy,
      Conditions conditions,
      List<Band> bands) {

    public Rule {
      bands = List.copyOf(bands);
    }
  }

  /**
   * The newest published policy of a rule set. The rule set id is the text of the Admin API as it
   * came. The rules are null when they were not asked for.
   */
  public record ActivePolicy(String ruleSetId, Revision revision, List<Rule> rules) {

    public ActivePolicy {
      rules = rules == null ? null : List.copyOf(rules);
    }
  }

  /**
   * True when a policy can exist under the id. Publishing accepts only letters, digits, dots,
   * underscores and hyphens, and the two dot names cannot be addressed in a path.
   */
  public static boolean publishable(String ruleSetId) {
    return PUBLISHABLE.matcher(ruleSetId).matches()
        && !ruleSetId.equals(".")
        && !ruleSetId.equals("..");
  }

  /** Whether the rule set has a published policy. */
  public boolean published(String token, String ruleSetId) {
    if (!publishable(ruleSetId)) {
      return false;
    }
    try {
      active(token, ruleSetId, false);
      return true;
    } catch (ToolFailure failure) {
      if (failure.code() == ToolErrorCode.NOT_PUBLISHED) {
        return false;
      }
      throw failure;
    }
  }

  /**
   * Asks for the published policy of a rule set with the exchanged token of the caller as the
   * bearer. The rules are read only when they are wanted, otherwise they are only counted.
   */
  public Fetched<ActivePolicy> active(String token, String ruleSetId, boolean withRules) {
    return http.send(AdminApiHttp.call(AdminEndpoint.ACTIVE_POLICY).id(ruleSetId), token)
        .map(root -> activePolicy(root, withRules));
  }

  /**
   * Asks for the newest published revisions of a rule set, newest first, at most as many as the
   * limit says. The list is empty for a rule set that was never published.
   */
  public Fetched<List<Revision>> history(String token, String ruleSetId, int limit) {
    return http.send(
            AdminApiHttp.call(AdminEndpoint.POLICY_HISTORY).id(ruleSetId).query("limit", limit),
            token)
        .map(PolicyClient::revisions);
  }

  private static ActivePolicy activePolicy(JsonNode root, boolean withRules) {
    JsonNode snapshot = UpstreamJson.rootObject(root, "policy");
    return new ActivePolicy(
        UpstreamJson.text(snapshot, "ruleSetId"),
        revision(snapshot),
        withRules ? rules(UpstreamJson.array(snapshot, "rules")) : null);
  }

  private static List<Revision> revisions(JsonNode root) {
    List<Revision> revisions = new ArrayList<>();
    for (JsonNode snapshot : UpstreamJson.rootArray(root, "history")) {
      revisions.add(revision(UpstreamJson.rootObject(snapshot, "history")));
    }
    return List.copyOf(revisions);
  }

  // The allow list of a snapshot. Every field that is not read here stays behind. The reason of a
  // counter reset is free text of the publisher, so only whether there is one is passed on.
  private static Revision revision(JsonNode snapshot) {
    return new Revision(
        UpstreamJson.integer(snapshot, "revision"),
        TextSanitizer.clean(UpstreamJson.text(snapshot, "counterEpoch"), COUNTER_EPOCH_LIMIT),
        UpstreamJson.timeOfIso(snapshot, "publishedAt"),
        UpstreamJson.array(snapshot, "rules").size(),
        UpstreamJson.nonEmptyText(snapshot, "resetReason") != null,
        UpstreamJson.optionalInteger(snapshot, "rollbackTarget"));
  }

  private static List<Rule> rules(JsonNode published) {
    List<Rule> rules = new ArrayList<>();
    for (JsonNode rule : published) {
      rules.add(rule(rule));
    }
    return rules;
  }

  // The allow list of a published rule. Its attributes and its own rule set id stay behind.
  private static Rule rule(JsonNode rule) {
    List<Band> bands = new ArrayList<>();
    for (JsonNode band : UpstreamJson.array(rule, "bands")) {
      bands.add(band(band));
    }
    return new Rule(
        UpstreamJson.text(rule, "id"),
        TextSanitizer.name(UpstreamJson.optionalText(rule, "name")),
        UpstreamJson.optionalBool(rule, "enabled"),
        TextSanitizer.tag(UpstreamJson.text(rule, "scope")),
        TextSanitizer.keyStrategyId(UpstreamJson.text(rule, "keyStrategyId")),
        TextSanitizer.tag(UpstreamJson.text(rule, "onLimitExceedPolicy")),
        conditions(rule),
        bands);
  }

  // An empty algorithm, period or zone counts as left out, as it does in FluxGate.
  private static Band band(JsonNode band) {
    String quotaPeriod = UpstreamJson.nonEmptyText(band, "quotaPeriod");
    String quotaZone = null;
    if (quotaPeriod != null) {
      String zoneId = UpstreamJson.nonEmptyText(band, "zoneId");
      quotaZone = zoneId == null ? DEFAULT_ZONE : zoneId;
    }
    return new Band(
        TextSanitizer.label(UpstreamJson.optionalText(band, "label")),
        UpstreamJson.integer(band, "windowSeconds"),
        UpstreamJson.integer(band, "capacity"),
        TextSanitizer.tag(UpstreamJson.nonEmptyText(band, "algorithm")),
        TextSanitizer.tag(quotaPeriod),
        TextSanitizer.tag(quotaZone));
  }

  private static Conditions conditions(JsonNode rule) {
    List<String> methods = UpstreamJson.optionalTexts(rule, "methods");
    List<String> pathPatterns = UpstreamJson.optionalTexts(rule, "pathPatterns");
    List<String> excluded = UpstreamJson.optionalTexts(rule, "excludePathPatterns");
    List<String> headers = headerNames(rule);
    int longest =
        Stream.of(methods, pathPatterns, excluded, headers).mapToInt(List::size).max().orElse(0);
    if (longest == 0) {
      return null;
    }
    return new Conditions(
        TextSanitizer.labels(methods, TextSanitizer.TAG_LIMIT, MAX_CONDITIONS),
        TextSanitizer.labels(pathPatterns, TextSanitizer.NAME_LIMIT, MAX_CONDITIONS),
        TextSanitizer.labels(excluded, TextSanitizer.NAME_LIMIT, MAX_CONDITIONS),
        TextSanitizer.labels(headers, TextSanitizer.TAG_LIMIT, MAX_CONDITIONS),
        longest > MAX_CONDITIONS);
  }

  // The headers that must be there and the ones that must have a certain value, which stays behind.
  // FluxGate ignores a header whose expected value is null.
  private static List<String> headerNames(JsonNode rule) {
    Set<String> names = new LinkedHashSet<>(UpstreamJson.optionalTexts(rule, "headerPresent"));
    JsonNode expected = UpstreamJson.optionalObject(rule, "headerEquals");
    if (expected != null) {
      for (Map.Entry<String, JsonNode> header : expected.properties()) {
        if (!header.getValue().isNull()) {
          names.add(header.getKey());
        }
      }
    }
    return List.copyOf(names);
  }
}
