package org.fluxgate.studio.mcp.tool;

import java.util.Locale;

/** The eight codes a tool error can carry. A client reads the code from the error text. */
public enum ToolErrorCode {
  INVALID_ARGUMENT,
  ACCESS_DENIED,
  NOT_FOUND,
  NOT_PUBLISHED,
  AMBIGUOUS_RULE,
  RATE_LIMITED,
  BACKEND_UNAVAILABLE,
  BACKEND_ERROR;

  /** The spelling that goes on the wire. */
  public String wireName() {
    return name().toLowerCase(Locale.ROOT);
  }
}
