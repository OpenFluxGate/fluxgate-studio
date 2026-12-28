package org.fluxgate.studio.mcp.exchange;

import org.fluxgate.studio.mcp.context.UpstreamAccess;

/**
 * How the token exchange for one request ended. Only a rejected subject token ends the request. The
 * other three kinds travel on as upstream access, granted or failed.
 */
public record ExchangeOutcome(Kind kind, UpstreamAccess access) {

  /** The four ways an exchange can end. */
  public enum Kind {
    OK,
    SUBJECT_REJECTED,
    UNAVAILABLE,
    MISCONFIGURED
  }

  static ExchangeOutcome ok(String token) {
    return new ExchangeOutcome(Kind.OK, UpstreamAccess.granted(token));
  }

  static ExchangeOutcome subjectRejected() {
    return new ExchangeOutcome(Kind.SUBJECT_REJECTED, null);
  }

  static ExchangeOutcome unavailable() {
    return new ExchangeOutcome(
        Kind.UNAVAILABLE, UpstreamAccess.failed(UpstreamAccess.FailureKind.UNAVAILABLE));
  }

  static ExchangeOutcome misconfigured() {
    return new ExchangeOutcome(
        Kind.MISCONFIGURED, UpstreamAccess.failed(UpstreamAccess.FailureKind.MISCONFIGURED));
  }
}
