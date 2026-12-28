package org.fluxgate.studio.mcp.exchange;

import java.util.regex.Pattern;

/**
 * Makes text that another party wrote safe for a log line. Control characters are replaced, the
 * text is cut, and a text with a very long word is dropped as a whole, because a token is one long
 * word while an error sentence is not.
 */
final class LogText {

  static final String OMITTED = "omitted";
  private static final int MAX_LENGTH = 120;

  /** More than 40 visible characters in a row. The whole text is searched before it is cut. */
  private static final Pattern LONG_WORD = Pattern.compile("[!-~]{41}");

  private LogText() {}

  static String safe(String text) {
    if (text == null || LONG_WORD.matcher(text).find()) {
      return OMITTED;
    }
    StringBuilder cleaned = new StringBuilder();
    for (int i = 0; i < text.length() && cleaned.length() < MAX_LENGTH; i++) {
      char current = text.charAt(i);
      cleaned.append(current > ' ' && current < 127 ? current : ' ');
    }
    String shown = cleaned.toString().trim();
    return shown.isEmpty() ? OMITTED : shown;
  }
}
