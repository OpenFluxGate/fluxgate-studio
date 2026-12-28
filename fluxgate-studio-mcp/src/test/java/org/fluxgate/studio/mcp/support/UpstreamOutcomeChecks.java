package org.fluxgate.studio.mcp.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubAdminApi.Fault;
import org.fluxgate.studio.mcp.support.StubAdminApi.Recorded;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.upstream.AdminEndpoint;
import tools.jackson.databind.JsonNode;

/**
 * Runs one tool against every outcome an Admin API call can have and checks the tool error each one
 * becomes. The bodies of the error answers are the captured ones of the real Admin API, and pages
 * of a proxy where only a proxy gives such an answer. A test of a tool passes a subject of its own,
 * a function that calls the tool with valid arguments, and the endpoint that the tool calls. The
 * outcome without any answer in time is left out because it takes as long as the time limit. The
 * test of the access tool covers it once.
 */
public final class UpstreamOutcomeChecks {

  public static final String REJECTED_PREFIX = "The Studio Admin API rejected the request: ";
  public static final String MISCONFIGURED =
      "The server is not set up correctly. An operator has to check its log.";
  public static final String MENU_OFF =
      "This menu is switched off in Studio for the role that this server uses. Call "
          + ToolNames.GET_ACCESS
          + " to see which tools work.";
  public static final String ROLE_NOT_ALLOWED =
      "The access that this server has for you in Studio does not allow this. An operator has to"
          + " check the roles of your account.";
  public static final String RULE_NOT_FOUND = "No rule with this id. Check ruleId and ruleSetId.";
  public static final String NOT_PUBLISHED =
      "No published policy for this rule set id. It was never published or the id does not exist."
          + " Services that load the stored rules can still enforce limits.";
  public static final String AMBIGUOUS_RULE =
      "Several rule sets contain a rule with this id. Pass ruleSetId.";
  public static final String STORAGE_UNAVAILABLE =
      "Studio storage is not available right now. If this does not pass, an operator has to check"
          + " the log of the Studio Admin API.";
  public static final String MONITORING_UNAVAILABLE =
      "Studio monitoring data is not available right now. The Admin API needs a few minutes to"
          + " prepare it after a restart, and also when a range in the past is asked for the first"
          + " time. Try the same call again in a minute. If it still fails after five minutes, an"
          + " operator has to check the log of the Studio Admin API.";
  public static final String NOT_REACHED =
      "The Studio Admin API cannot be reached right now. Try again in a little while.";
  public static final String ANSWER_TOO_LARGE =
      "The answer of the Studio Admin API is larger than this server accepts. ";
  public static final String NO_ANSWER = "The Studio Admin API did not answer in time.";
  public static final String FAILED = "The Studio Admin API failed to answer the request.";

  /** Texts of the captured error answers that must stay inside this server. */
  private static final String[] UPSTREAM_TEXTS = {
    "Storage connection failed",
    "An unexpected error occurred",
    "This menu is disabled for your role",
    "Rule not found",
    "Rule ID is ambiguous",
    "Published policy not found",
    "Bad Request",
    "Service Unavailable",
    "Internal Server Error",
    "no-such-endpoint",
    "timestamp"
  };

  private UpstreamOutcomeChecks() {}

  private static Fault captured(String fixtureName) {
    Fixtures.Fixture fixture = Fixtures.load(fixtureName);
    return Fault.status(
        fixture.status(),
        fixture.contentType(),
        new String(fixture.body(), StandardCharsets.UTF_8));
  }

  /** Asserts one tool error with its exact sentence and that nothing from inside leaks. */
  public static JsonNode assertError(Reply reply, String code, String message) {
    JsonNode error = ToolAssertions.assertToolError(reply, code);
    assertThat(error.path("message").asString()).as("message of %s", code).isEqualTo(message);
    ToolAssertions.assertNoLeak(reply, UPSTREAM_TEXTS);
    assertThat(reply.headerValues("WWW-Authenticate")).isEmpty();
    return error;
  }

  /**
   * Scripts every outcome for the subject, calls the tool each time and checks the answer. The
   * function gets the bearer token of the caller and returns the reply of one tool call with valid
   * arguments. At the end every request that reached the stub must have carried the exchanged token
   * and never the token of the caller.
   */
  public static void assertEveryOutcome(
      String subject, Function<String, Reply> call, AdminEndpoint endpoint) {
    StubIssuer issuer = TestEnvironment.issuer();
    StubAdminApi adminApi = TestEnvironment.adminApi();
    StubAdminApi.Script script = adminApi.subject(subject);
    String token = issuer.mint(subject);
    try {
      new Outcomes(script, () -> call.apply(token), endpoint).assertAll();
      assertThat(adminApi.requests().stream().filter(r -> r.path().equals("/redirected")).count())
          .as("a redirect is never followed")
          .isZero();
    } finally {
      script.fault(null);
    }

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).as("every outcome was an answer to a real call").hasSizeGreaterThan(30);
    assertThat(issuer.exchangesOf(subject)).hasSize(1);
    String exchanged = issuer.exchangesOf(subject).get(0).issuedTokenSha256();
    for (Recorded request : requests) {
      assertThat(request.bearerSha256().equals(exchanged))
          .as("the bearer of %s %s is the exchanged token", request.method(), request.path())
          .isTrue();
      assertThat(request.bearerSha256().equals(StubIssuer.sha256(token)))
          .as("the bearer of %s %s is the token of the caller", request.method(), request.path())
          .isFalse();
      assertThat(request.accept()).isEqualTo("application/json");
    }
  }

  /** The table of outcomes for one tool. */
  private record Outcomes(
      StubAdminApi.Script script, Supplier<Reply> call, AdminEndpoint endpoint) {

    void assertAll() {
      refusals();
      missingAndConflict();
      notAvailable();
      unusableAnswers();
      tooLargeAnswers();
      expect(Fault.reset(), "backend_unavailable", NO_ANSWER);
    }

    private JsonNode expect(Fault fault, String code, String message) {
      script.fault(fault);
      return assertError(call.get(), code, message);
    }

    // What the Admin API says about the request, the token and the role of the caller.
    private void refusals() {
      JsonNode rejected =
          expect(
              captured("overview.window-invalid.user"),
              "invalid_argument",
              REJECTED_PREFIX + "Invalid field 'window': must be one of: 5m, 15m, 1h, 6h, 24h");
      assertThat(rejected.has("argument")).isFalse();
      expect(proxyPage(400), "backend_error", FAILED);
      expect(Fault.status(400), "backend_error", FAILED);

      // Every tool error is checked for the status 200, so this is never a 401 of the endpoint.
      expect(captured("auth.garbage-token.me"), "backend_error", MISCONFIGURED);
      expect(captured("menu-gate.2-rules-off.rules.user"), "access_denied", MENU_OFF);
      expect(captured("denied.audit-list.user"), "access_denied", ROLE_NOT_ALLOWED);
      expect(proxyPage(403), "backend_error", FAILED);
      // An API gateway can send a message as well, but the Admin API always sends its status too.
      expect(
          Fault.status(403, "application/json", "{\"message\":\"no\"}"), "backend_error", FAILED);
    }

    // Without the message of the Admin API a missing page is no fact about a rule or a policy.
    private void missingAndConflict() {
      Fault missing = captured("rule.not-found.user");
      switch (endpoint) {
        case RULE, SIMULATE -> expect(missing, "not_found", RULE_NOT_FOUND);
        case ACTIVE_POLICY -> expect(missing, "not_published", NOT_PUBLISHED);
        default -> expect(missing, "backend_error", FAILED);
      }
      expect(proxyPage(404), "backend_error", FAILED);
      expect(Fault.status(404), "backend_error", FAILED);
      expect(Fault.status(404, "application/json", "{\"status\":404}"), "backend_error", FAILED);
      expectConflict(captured("rule.ambiguous.user"));
    }

    private void expectConflict(Fault conflict) {
      switch (endpoint) {
        case RULE, SIMULATE -> expect(conflict, "ambiguous_rule", AMBIGUOUS_RULE);
        default -> expect(conflict, "backend_error", FAILED);
      }
    }

    private void notAvailable() {
      expect(captured("outage.mongo-stopped.me.user"), "backend_unavailable", unavailable());
      expect(captured("overview.rollups-warming.user"), "backend_unavailable", unavailable());
      for (int status : new int[] {429, 502, 503, 504}) {
        expect(proxyPage(status), "backend_unavailable", NOT_REACHED);
      }
    }

    private String unavailable() {
      return switch (endpoint) {
        case OVERVIEW, TIMESERIES, TOP_REJECTED -> MONITORING_UNAVAILABLE;
        default -> STORAGE_UNAVAILABLE;
      };
    }

    private void unusableAnswers() {
      expect(captured("misc.unknown-path.user"), "backend_error", FAILED);
      expect(proxyPage(501), "backend_error", FAILED);
      expect(Fault.garbage(), "backend_error", FAILED);
      String text = "\"" + StubAdminApi.BODY_MARKER + "\"";
      expect(Fault.status(200, "application/json", text), "backend_error", FAILED);
      expect(Fault.status(204), "backend_error", FAILED);
      expect(Fault.redirect(), "backend_error", FAILED);
    }

    // A body above the limit is a failure of its own only when the status tells a success. With
    // any other status it is not read, so the answer counts as one without a message.
    private void tooLargeAnswers() {
      int limit = TestEnvironment.UPSTREAM_MAX_RESPONSE_BYTES;
      String wayOut =
          switch (endpoint) {
            case RULES -> "Ask again with a smaller size.";
            case POLICY_HISTORY -> "Ask again with a smaller limit.";
            default -> "An operator has to raise the limit.";
          };
      expect(Fault.oversized(limit + 1, true), "backend_error", ANSWER_TOO_LARGE + wayOut);
      expect(Fault.oversized(limit + 1, false), "backend_error", ANSWER_TOO_LARGE + wayOut);

      String large = "{\"message\":\"" + "x".repeat(limit) + "\"}";
      expect(Fault.status(400, "application/json", large), "backend_error", FAILED);
      expect(Fault.status(401, "application/json", large), "backend_error", MISCONFIGURED);
      expect(Fault.status(403, "application/json", large), "backend_error", FAILED);
      expect(Fault.status(404, "application/json", large), "backend_error", FAILED);
      expectConflict(Fault.status(409, "application/json", large));
      expect(Fault.status(500, "application/json", large), "backend_error", FAILED);
      expect(Fault.status(502, "application/json", large), "backend_unavailable", NOT_REACHED);
      expect(Fault.status(503, "application/json", large), "backend_unavailable", NOT_REACHED);
    }

    private static Fault proxyPage(int status) {
      return Fault.status(status, "text/html", "<html>" + StubAdminApi.BODY_MARKER + "</html>");
    }
  }
}
