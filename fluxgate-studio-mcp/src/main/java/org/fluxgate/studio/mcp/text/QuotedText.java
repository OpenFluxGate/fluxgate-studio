package org.fluxgate.studio.mcp.text;

/**
 * The form in which text of a caller stands in a log line. The text is cleaned, cut and put in
 * quotes. A quote, a backslash and an equals sign inside it are written as JSON escapes. So a
 * quoted value is a JSON string that ends at the next quote, and nothing in it looks like another
 * pair of the line.
 */
public final class QuotedText {

  private QuotedText() {}

  /** The text in quotes, cut to the given number of code points before it is escaped. */
  public static String of(String text, int maxCodePoints) {
    String escaped =
        TextSanitizer.clean(text, maxCodePoints)
            .replace("\\", "\\u005c")
            .replace("\"", "\\u0022")
            .replace("=", "\\u003d");
    return '"' + escaped + '"';
  }
}
