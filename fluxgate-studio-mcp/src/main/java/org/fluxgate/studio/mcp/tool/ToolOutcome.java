package org.fluxgate.studio.mcp.tool;

import tools.jackson.databind.node.ObjectNode;

/**
 * The answer of one tool call in a form that belongs to no protocol revision. A success has the
 * payload tree and the same JSON as text. An error has only the text with the error object and no
 * structured content, because an error does not follow the output schema of the tool. The code is
 * ok or the wire name of the error code.
 */
public record ToolOutcome(boolean error, String code, String text, ObjectNode structured) {

  public static final String OK = "ok";

  static ToolOutcome success(String text, ObjectNode structured) {
    return new ToolOutcome(false, OK, text, structured);
  }

  static ToolOutcome failure(ToolErrorCode code, String text) {
    return new ToolOutcome(true, code.wireName(), text, null);
  }
}
