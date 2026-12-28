package org.fluxgate.studio.mcp.upstream;

/**
 * The nine calls of the Admin API that this server may make, and no other. A call is named by one
 * of these constants, never by a path or an address. The kind decides how a failed answer is turned
 * into a tool error.
 */
public enum AdminEndpoint {
  ME("GET", "/api/me", Kind.PLAIN),
  OVERVIEW("GET", "/api/monitoring/overview", Kind.MONITORING),
  RULES("GET", "/api/rules", Kind.PLAIN),
  RULE("GET", "/api/rules/{id}", Kind.RULE_BY_ID),
  SIMULATE("POST", "/api/rules/{id}/simulate", Kind.RULE_BY_ID),
  TIMESERIES("GET", "/api/monitoring/timeseries", Kind.MONITORING),
  TOP_REJECTED("GET", "/api/monitoring/top-rejected", Kind.MONITORING),
  ACTIVE_POLICY("GET", "/api/rule-sets/{id}/active", Kind.ACTIVE_POLICY),
  POLICY_HISTORY("GET", "/api/rule-sets/{id}/history", Kind.PLAIN);

  /** What an answer with status 404, 409 or 503 means for a call. */
  public enum Kind {
    /** Neither 404 nor 409 is expected, so both count as a failure of the Admin API. */
    PLAIN,
    /** Like a plain call, but for data that the Admin API first has to prepare. */
    MONITORING,
    /** A call for one rule by its id. The rule can be missing or exist in several rule sets. */
    RULE_BY_ID,
    /** The call for the published policy of a rule set, which can be missing. */
    ACTIVE_POLICY
  }

  static final String ID_PLACEHOLDER = "{id}";

  /**
   * The one rule id that the call for one rule cannot carry. The Admin API answers its path with
   * every rule, so a rule with this id can be listed but not looked up.
   */
  public static final String EXPORT_PATH = "export";

  private final String method;
  private final String pathTemplate;
  private final Kind kind;

  AdminEndpoint(String method, String pathTemplate, Kind kind) {
    this.method = method;
    this.pathTemplate = pathTemplate;
    this.kind = kind;
  }

  public String method() {
    return method;
  }

  public String pathTemplate() {
    return pathTemplate;
  }

  public Kind kind() {
    return kind;
  }

  boolean hasId() {
    return pathTemplate.contains(ID_PLACEHOLDER);
  }

  /** Method and path template, the text that results name as their source. */
  public String source() {
    return method + " " + pathTemplate;
  }
}
