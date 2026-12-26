package org.fluxgate.studio.mcp.text;

import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;

/**
 * Names for the log what went wrong with a connection to Keycloak or to the Admin API. The name is
 * the type of an exception and never its message, because a message can hold an address with
 * argument values. Both sides use the same names, so one list explains them to an operator.
 */
public final class CauseName {

  private CauseName() {}

  /**
   * The last cause says most, with two exceptions. Below a refused connection the client has a
   * closed channel, and below a connection that took too long it has a refused one.
   */
  public static String of(Throwable failure) {
    Throwable cause = failure;
    while (cause.getCause() != null
        && !(cause instanceof HttpTimeoutException)
        && !(cause instanceof ConnectException
            && cause.getCause() instanceof ClosedChannelException)) {
      cause = cause.getCause();
    }
    return cause.getClass().getSimpleName();
  }
}
