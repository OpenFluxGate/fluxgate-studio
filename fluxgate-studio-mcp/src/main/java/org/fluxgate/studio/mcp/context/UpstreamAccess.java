package org.fluxgate.studio.mcp.context;

/**
 * What the token exchange gave this request for calls to the Admin API. Either the access was
 * granted and carries the upstream token, or it failed and carries the kind of failure. No string
 * form of either holds a token.
 */
public sealed interface UpstreamAccess permits UpstreamAccess.Granted, UpstreamAccess.Failed {

  /** Why no upstream token is available. */
  enum FailureKind {
    /** The authorization server did not answer in time, failed or asked for a try later. */
    UNAVAILABLE,
    /** The exchange is set up wrongly or returned a token that must not be used. */
    MISCONFIGURED
  }

  static UpstreamAccess granted(String token) {
    return new Granted(token);
  }

  static UpstreamAccess failed(FailureKind kind) {
    return new Failed(kind);
  }

  /**
   * Access with the upstream token. It is a class and not a record on purpose, so that neither the
   * generated string form nor a JSON mapper can show the token.
   */
  final class Granted implements UpstreamAccess {

    private final String token;

    private Granted(String token) {
      if (token == null || token.isBlank()) {
        throw new IllegalArgumentException("Granted access needs a token");
      }
      this.token = token;
    }

    /** The bearer for the Admin API. Pass it on, never log it and never return it. */
    public String token() {
      return token;
    }

    @Override
    public String toString() {
      return "UpstreamAccess[granted]";
    }
  }

  /** No upstream token for this request. */
  record Failed(FailureKind kind) implements UpstreamAccess {

    public Failed {
      if (kind == null) {
        throw new IllegalArgumentException("Failed access needs a kind");
      }
    }

    @Override
    public String toString() {
      return "UpstreamAccess[failed " + kind + "]";
    }
  }
}
