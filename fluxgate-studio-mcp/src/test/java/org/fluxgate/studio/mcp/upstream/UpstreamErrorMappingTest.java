package org.fluxgate.studio.mcp.upstream;

import static org.assertj.core.api.Assertions.assertThat;

import org.fluxgate.studio.mcp.support.UpstreamOutcomeChecks;
import org.fluxgate.studio.mcp.tool.ToolErrorCode;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.fluxgate.studio.mcp.upstream.AdminEndpoint.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * The table that turns an outcome of an Admin API call into a tool error, for every one of the nine
 * endpoints. The decision follows the endpoint and the status, never a message text.
 */
@ExtendWith(OutputCaptureExtension.class)
class UpstreamErrorMappingTest {

  private static final String FAILED = "The Studio Admin API failed to answer the request.";
  private static final String MISCONFIGURED =
      "The server is not set up correctly. An operator has to check its log.";
  private static final String NOT_REACHED =
      "The Studio Admin API cannot be reached right now. Try again in a little while.";
  private static final String MONITORING_UNAVAILABLE =
      "Studio monitoring data is not available right now. The Admin API needs a few minutes to"
          + " prepare it after a restart, and also when a range in the past is asked for the first"
          + " time. Try the same call again in a minute. If it still fails after five minutes, an"
          + " operator has to check the log of the Studio Admin API.";
  private static final String STORAGE_UNAVAILABLE =
      "Studio storage is not available right now. If this does not pass, an operator has to check"
          + " the log of the Studio Admin API.";
  private static final String TOO_LARGE =
      "The answer of the Studio Admin API is larger than this server accepts. ";

  private static void assertFailure(
      ToolFailure failure, ToolErrorCode code, String message, Integer status) {
    assertThat(failure.code()).isEqualTo(code);
    assertThat(failure.getMessage()).isEqualTo(message);
    assertThat(failure.upstreamStatus()).isEqualTo(status);
    assertThat(failure.argument()).isNull();
    assertThat(failure.retryAfterSeconds()).isNull();
  }

  /** An error answer as the Admin API writes it. */
  private static ToolFailure explained(AdminEndpoint endpoint, int status, String message) {
    return UpstreamErrorMapping.forStatus(endpoint, status, true, message);
  }

  /** An error answer with a page, or with JSON that has no message. */
  private static ToolFailure withPage(AdminEndpoint endpoint, int status) {
    return UpstreamErrorMapping.forStatus(endpoint, status, true, null);
  }

  private static ToolFailure withoutBody(AdminEndpoint endpoint, int status) {
    return UpstreamErrorMapping.forStatus(endpoint, status, false, null);
  }

  @Test
  void theNineEndpointsHaveTheirMethodPathAndKind() {
    assertThat(AdminEndpoint.values()).hasSize(9);
    assertThat(AdminEndpoint.ME.source()).isEqualTo("GET /api/me");
    assertThat(AdminEndpoint.OVERVIEW.source()).isEqualTo("GET /api/monitoring/overview");
    assertThat(AdminEndpoint.RULES.source()).isEqualTo("GET /api/rules");
    assertThat(AdminEndpoint.RULE.source()).isEqualTo("GET /api/rules/{id}");
    assertThat(AdminEndpoint.SIMULATE.source()).isEqualTo("POST /api/rules/{id}/simulate");
    assertThat(AdminEndpoint.TIMESERIES.source()).isEqualTo("GET /api/monitoring/timeseries");
    assertThat(AdminEndpoint.TOP_REJECTED.source()).isEqualTo("GET /api/monitoring/top-rejected");
    assertThat(AdminEndpoint.ACTIVE_POLICY.source()).isEqualTo("GET /api/rule-sets/{id}/active");
    assertThat(AdminEndpoint.POLICY_HISTORY.source()).isEqualTo("GET /api/rule-sets/{id}/history");
    for (AdminEndpoint endpoint : AdminEndpoint.values()) {
      Kind expected =
          switch (endpoint) {
            case OVERVIEW, TIMESERIES, TOP_REJECTED -> Kind.MONITORING;
            case RULE, SIMULATE -> Kind.RULE_BY_ID;
            case ACTIVE_POLICY -> Kind.ACTIVE_POLICY;
            case ME, RULES, POLICY_HISTORY -> Kind.PLAIN;
          };
      assertThat(endpoint.kind()).as(endpoint.name()).isEqualTo(expected);
      assertThat(endpoint.hasId()).isEqualTo(endpoint.pathTemplate().contains("{id}"));
      assertThat(endpoint.method()).isIn("GET", "POST");
    }
  }

  @Test
  void aStatusThatMeansTheSameForEveryEndpoint() {
    for (AdminEndpoint endpoint : AdminEndpoint.values()) {
      assertFailure(
          explained(endpoint, 400, "Invalid field 'window'"),
          ToolErrorCode.INVALID_ARGUMENT,
          "The Studio Admin API rejected the request: Invalid field 'window'",
          400);
      assertFailure(withoutBody(endpoint, 401), ToolErrorCode.BACKEND_ERROR, MISCONFIGURED, 401);
      assertFailure(
          explained(endpoint, 403, "any text at all"),
          ToolErrorCode.ACCESS_DENIED,
          UpstreamOutcomeChecks.MENU_OFF,
          403);
      assertFailure(
          withoutBody(endpoint, 403),
          ToolErrorCode.ACCESS_DENIED,
          UpstreamOutcomeChecks.ROLE_NOT_ALLOWED,
          403);
      for (int status : new int[] {100, 301, 302, 402, 405, 408, 418, 500, 501, 505, 599}) {
        assertFailure(
            explained(endpoint, status, "An unexpected error occurred"),
            ToolErrorCode.BACKEND_ERROR,
            FAILED,
            status);
      }
    }
  }

  @Test
  void storageThatIsNotAvailableIsExplainedInOneWayForMonitoringDataAndInAnotherForTheRest() {
    for (AdminEndpoint endpoint : AdminEndpoint.values()) {
      String sentence =
          switch (endpoint) {
            case OVERVIEW, TIMESERIES, TOP_REJECTED -> MONITORING_UNAVAILABLE;
            case ME, RULES, RULE, SIMULATE, ACTIVE_POLICY, POLICY_HISTORY -> STORAGE_UNAVAILABLE;
          };
      assertFailure(
          explained(endpoint, 503, "Storage connection failed"),
          ToolErrorCode.BACKEND_UNAVAILABLE,
          sentence,
          503);
    }
  }

  @Test
  void notFoundAndConflictDependOnTheKindOfTheEndpoint() {
    for (AdminEndpoint endpoint : AdminEndpoint.values()) {
      ToolFailure missing = explained(endpoint, 404, "Rule not found: x");
      ToolFailure twice = explained(endpoint, 409, "Rule ID is ambiguous");
      switch (endpoint.kind()) {
        case RULE_BY_ID -> {
          assertFailure(
              missing,
              ToolErrorCode.NOT_FOUND,
              "No rule with this id. Check ruleId and ruleSetId.",
              404);
          assertFailure(
              twice,
              ToolErrorCode.AMBIGUOUS_RULE,
              "Several rule sets contain a rule with this id. Pass ruleSetId.",
              409);
        }
        case ACTIVE_POLICY -> {
          assertFailure(
              missing,
              ToolErrorCode.NOT_PUBLISHED,
              "No published policy for this rule set id. It was never published or the id does"
                  + " not exist. Services that load the stored rules can still enforce limits.",
              404);
          assertFailure(twice, ToolErrorCode.BACKEND_ERROR, FAILED, 409);
        }
        case PLAIN, MONITORING -> {
          assertFailure(missing, ToolErrorCode.BACKEND_ERROR, FAILED, 404);
          assertFailure(twice, ToolErrorCode.BACKEND_ERROR, FAILED, 409);
        }
      }
    }
  }

  /**
   * A proxy that refuses a call, or that has nobody to pass it to, says nothing about a rule, a
   * policy, a role or the storage. The operator reads who answered.
   */
  @Test
  void anAnswerThatOnlyAProxyGivesIsToldAndLoggedAsTheAnswerOfAProxy(CapturedOutput output) {
    for (AdminEndpoint endpoint : AdminEndpoint.values()) {
      for (int status : new int[] {403, 404, 429, 502, 503, 504}) {
        boolean refused = status == 403 || status == 404;
        assertFailure(
            withPage(endpoint, status),
            refused ? ToolErrorCode.BACKEND_ERROR : ToolErrorCode.BACKEND_UNAVAILABLE,
            refused ? FAILED : NOT_REACHED,
            status);

        assertThat(output.getAll().lines().filter(line -> line.contains(endpoint.source() + " ")))
            .as("%s with %d", endpoint, status)
            .last()
            .asString()
            .contains(
                "WARN",
                "A proxy in front of the Admin API answered "
                    + endpoint.source()
                    + " with the status "
                    + status);
      }
      assertThat(output.getAll().lines().filter(line -> line.contains(endpoint.source() + " ")))
          .as("one line for every answer to %s", endpoint)
          .hasSize(6);
    }
  }

  @Test
  void withoutABodyTheAnswerOfAProxyIsStillOneExceptForARefusedRole() {
    for (AdminEndpoint endpoint : AdminEndpoint.values()) {
      assertFailure(withoutBody(endpoint, 404), ToolErrorCode.BACKEND_ERROR, FAILED, 404);
      for (int status : new int[] {429, 502, 503, 504}) {
        assertFailure(
            withoutBody(endpoint, status), ToolErrorCode.BACKEND_UNAVAILABLE, NOT_REACHED, status);
      }
    }
  }

  /** The caller did nothing wrong, so the answer must not ask it to change an argument. */
  @Test
  void aRequestThatWasRefusedOnTheWayIsNoMistakeOfTheCaller(CapturedOutput output) {
    for (AdminEndpoint endpoint : AdminEndpoint.values()) {
      assertFailure(withPage(endpoint, 400), ToolErrorCode.BACKEND_ERROR, FAILED, 400);
      assertFailure(withoutBody(endpoint, 400), ToolErrorCode.BACKEND_ERROR, FAILED, 400);
      assertThat(output.getAll())
          .contains(
              "The web server of the Admin API or a proxy in front of it refused "
                  + endpoint.source()
                  + " with the status 400");
    }
  }

  @Test
  void anAnswerThatIsTooLargeNamesTheWayOut() {
    for (AdminEndpoint endpoint : AdminEndpoint.values()) {
      String wayOut =
          switch (endpoint) {
            case RULES -> "Ask again with a smaller size.";
            case POLICY_HISTORY -> "Ask again with a smaller limit.";
            case ME, OVERVIEW, TIMESERIES, TOP_REJECTED, RULE, SIMULATE, ACTIVE_POLICY ->
                "An operator has to raise the limit.";
          };
      assertFailure(
          UpstreamErrorMapping.oversized(endpoint, 200),
          ToolErrorCode.BACKEND_ERROR,
          TOO_LARGE + wayOut,
          200);
    }
  }

  @Test
  void theMessageOfARejectedRequestIsCleanedAndCut() {
    ToolFailure failure =
        explained(AdminEndpoint.OVERVIEW, 400, "first\r\nsecond\u202e\u200b " + "m".repeat(300));

    assertThat(failure.getMessage())
        .isEqualTo(
            "The Studio Admin API rejected the request: first second  "
                + "m".repeat(186)
                + "\u2026");
    assertThat(explained(AdminEndpoint.OVERVIEW, 400, "\u0000\n\t").getMessage())
        .isEqualTo("The Studio Admin API rejected the request.");
  }

  @Test
  void outcomesWithoutAUsableAnswer(CapturedOutput output) {
    assertFailure(
        UpstreamErrorMapping.unreachable(AdminEndpoint.RULES, "HttpTimeoutException"),
        ToolErrorCode.BACKEND_UNAVAILABLE,
        "The Studio Admin API did not answer in time.",
        null);
    assertFailure(
        UpstreamErrorMapping.noPlace(AdminEndpoint.RULES),
        ToolErrorCode.BACKEND_UNAVAILABLE,
        "The Studio Admin API did not answer in time.",
        null);
    assertFailure(
        UpstreamErrorMapping.failedCall(AdminEndpoint.RULES, "IllegalStateException"),
        ToolErrorCode.BACKEND_ERROR,
        FAILED,
        null);
    UpstreamErrorMapping.oversized(AdminEndpoint.RULES, 200);
    assertFailure(
        UpstreamErrorMapping.unreadable(AdminEndpoint.RULES, 200),
        ToolErrorCode.BACKEND_ERROR,
        FAILED,
        200);
    assertFailure(withPage(AdminEndpoint.RULES, 500), ToolErrorCode.BACKEND_ERROR, FAILED, 500);

    assertThat(output.getAll())
        .contains(
            "The Admin API answered GET /api/rules with the status 500",
            "The Admin API gave no answer in time for GET /api/rules, cause HttpTimeoutException",
            "No place became free in time for the large answer to GET /api/rules. Too many large"
                + " answers arrived at once for the heap of this server",
            "The call GET /api/rules to the Admin API failed, cause IllegalStateException",
            "The Admin API answered GET /api/rules with a body above the size limit of"
                + " STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES",
            "The Admin API answered GET /api/rules with a body that is not JSON");
  }

  @Test
  void aRefusedServiceTokenIsLoggedForTheOperator(CapturedOutput output) {
    withoutBody(AdminEndpoint.TIMESERIES, 401);

    assertThat(output.getAll())
        .contains(
            "ERROR",
            "The Admin API refused the exchanged token for GET /api/monitoring/timeseries",
            "the audience, the issuer and the signing keys");
  }
}
