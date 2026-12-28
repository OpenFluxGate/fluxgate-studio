package org.fluxgate.studio.mcp.upstream;

import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one place that turns an outcome of an Admin API call into a tool failure. The decision
 * follows the endpoint that was called and the status of the answer, never the text of a message.
 * The only look at the body is whether there is one and whether it is a JSON object with its status
 * as a number and a message. The Admin API explains a 400, a 404 and a 503 with a message, and a
 * 403 as well when a menu is switched off. Its 403 for a role has no body. An answer that does not
 * fit this comes from its web server or from a proxy in front of it. Nothing of a body reaches a
 * caller, except the cleaned message of a 400 answer.
 */
final class UpstreamErrorMapping {

  private static final Logger log = LoggerFactory.getLogger(UpstreamErrorMapping.class);

  private UpstreamErrorMapping() {}

  /**
   * An answer with a status outside the 200 range. The message is the one of a JSON error body, or
   * null when the body is empty, is no JSON object or lacks the status or the message.
   */
  static ToolFailure forStatus(
      AdminEndpoint endpoint, int status, boolean hasBody, String message) {
    ToolFailure failure =
        switch (status) {
          case 400 ->
              message != null
                  ? ToolFailure.rejectedByAdminApi(TextSanitizer.upstreamMessage(message))
                  : refusedOnTheWay(endpoint);
          case 401 -> serviceTokenRefused(endpoint);
          case 403 -> notAllowed(endpoint, hasBody, message);
          case 404 ->
              message != null
                  ? missing(endpoint, status)
                  : answerOfProxy(endpoint, status, ToolFailure.adminApiFailed());
          case 409 ->
              endpoint.kind() == AdminEndpoint.Kind.RULE_BY_ID
                  ? ToolFailure.ambiguousRule()
                  : unexpectedStatus(endpoint, status);
          case 429, 502, 504 -> answerOfProxy(endpoint, status, ToolFailure.stoppedByProxy());
          case 503 ->
              message != null
                  ? outOfService(endpoint)
                  : answerOfProxy(endpoint, status, ToolFailure.stoppedByProxy());
          default -> unexpectedStatus(endpoint, status);
        };
    return failure.withUpstreamStatus(status);
  }

  // The caller of the tool cannot repair this, so it must never look like a sign in problem.
  private static ToolFailure serviceTokenRefused(AdminEndpoint endpoint) {
    log.error(
        "The Admin API refused the exchanged token for {}. Check that it accepts the audience, the"
            + " issuer and the signing keys of the tokens this server gets from the exchange",
        endpoint.source());
    return ToolFailure.serverMisconfigured();
  }

  // Every argument was checked before the call, so the caller cannot repair this either.
  private static ToolFailure refusedOnTheWay(AdminEndpoint endpoint) {
    log.warn(
        "The web server of the Admin API or a proxy in front of it refused {} with the status 400."
            + " One reason is an exchanged token that is too long for the head of a request",
        endpoint.source());
    return ToolFailure.adminApiFailed();
  }

  private static ToolFailure notAllowed(AdminEndpoint endpoint, boolean hasBody, String message) {
    if (message != null) {
      return ToolFailure.menuSwitchedOff();
    }
    return hasBody
        ? answerOfProxy(endpoint, 403, ToolFailure.adminApiFailed())
        : ToolFailure.roleNotAllowed();
  }

  private static ToolFailure outOfService(AdminEndpoint endpoint) {
    return endpoint.kind() == AdminEndpoint.Kind.MONITORING
        ? ToolFailure.monitoringUnavailable()
        : ToolFailure.storageUnavailable();
  }

  private static ToolFailure missing(AdminEndpoint endpoint, int status) {
    return switch (endpoint.kind()) {
      case RULE_BY_ID -> ToolFailure.ruleNotFound();
      case ACTIVE_POLICY -> ToolFailure.notPublished();
      case PLAIN, MONITORING -> unexpectedStatus(endpoint, status);
    };
  }

  // The Admin API never answers like this, so the answer says nothing about a rule or a policy.
  private static ToolFailure answerOfProxy(
      AdminEndpoint endpoint, int status, ToolFailure failure) {
    log.warn(
        "A proxy in front of the Admin API answered {} with the status {}",
        endpoint.source(),
        status);
    return failure;
  }

  private static ToolFailure unexpectedStatus(AdminEndpoint endpoint, int status) {
    log.warn("The Admin API answered {} with the status {}", endpoint.source(), status);
    return ToolFailure.adminApiFailed();
  }

  /** No answer arrived in time, or the connection failed. The cause is named by its type only. */
  static ToolFailure unreachable(AdminEndpoint endpoint, String causeName) {
    log.warn("The Admin API gave no answer in time for {}, cause {}", endpoint.source(), causeName);
    return ToolFailure.adminApiUnreachable();
  }

  /** The time of the call was over before a large answer got a place in memory. */
  static ToolFailure noPlace(AdminEndpoint endpoint) {
    log.warn(
        "No place became free in time for the large answer to {}. Too many large answers arrived at"
            + " once for the heap of this server",
        endpoint.source());
    return ToolFailure.adminApiUnreachable();
  }

  /** The call failed inside the HTTP client for another reason than a missing answer. */
  static ToolFailure failedCall(AdminEndpoint endpoint, String causeName) {
    log.error("The call {} to the Admin API failed, cause {}", endpoint.source(), causeName);
    return ToolFailure.adminApiFailed();
  }

  /** A body of a successful answer that is larger than the limit. It was not parsed. */
  static ToolFailure oversized(AdminEndpoint endpoint, int status) {
    log.warn(
        "The Admin API answered {} with a body above the size limit of"
            + " STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES",
        endpoint.source());
    String sizeArgument =
        switch (endpoint) {
          case RULES -> "size";
          case POLICY_HISTORY -> "limit";
          default -> null;
        };
    return ToolFailure.adminApiAnswerTooLarge(sizeArgument).withUpstreamStatus(status);
  }

  /** A body of a successful answer that is not JSON. */
  static ToolFailure unreadable(AdminEndpoint endpoint, int status) {
    log.warn("The Admin API answered {} with a body that is not JSON", endpoint.source());
    return ToolFailure.adminApiFailed().withUpstreamStatus(status);
  }
}
