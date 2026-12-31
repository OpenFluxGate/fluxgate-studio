package org.fluxgate.studio.mcp.tools.rules;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.zip.CRC32;
import org.fluxgate.studio.mcp.tool.ToolFailure;

/**
 * The address of the page of the console on which an administrator reviews a prepared change. It
 * holds the whole change, so nothing is stored anywhere. What changes stands in it twice, as it is
 * wanted and as it is stored now, so that the console notices when the rule changed in between. The
 * check value at the end covers everything before it. Without it an address that lost its end on
 * the way could still name a change, only to another number. The console reads exactly this form
 * and refuses every other.
 */
final class ReviewAddress {

  /** A longer address gets lost in the cookie that keeps it during a sign in to the console. */
  static final int MAX_CHARACTERS = 2_000;

  /** Stands for a limit that does not exist, before it is added or after it is removed. */
  static final String NONE = "none";

  private static final String STORED = "was.";

  private final String console;
  private final String page;
  private final Map<String, String> parts = new LinkedHashMap<>();
  private boolean changes;

  private ReviewAddress(String console, String page) {
    this.console = console;
    this.page = page;
  }

  static ReviewAddress ofChange(String console) {
    return new ReviewAddress(console, "change");
  }

  static ReviewAddress ofNewRule(String console) {
    return new ReviewAddress(console, "new");
  }

  ReviewAddress with(String name, String value) {
    parts.put(name, value);
    return this;
  }

  /** Adds something that changes. A value that stays the same is left out. */
  void change(String name, String wanted, String stored) {
    if (!wanted.equals(stored)) {
      parts.put(name, wanted);
      parts.put(STORED + name, stored);
      changes = true;
    }
  }

  boolean changesSomething() {
    return changes;
  }

  @Override
  public String toString() {
    String query =
        parts.entrySet().stream()
            .map(part -> part.getKey() + "=" + encoded(part.getValue()))
            .collect(Collectors.joining("&"));
    String address = console + "/rules/" + page + "?" + query + "&check=" + checkValue();
    if (address.length() > MAX_CHARACTERS) {
      throw ToolFailure.changeTooLong(MAX_CHARACTERS);
    }
    return address;
  }

  // It covers the readable form, so another way to write the same characters does not matter.
  private String checkValue() {
    StringBuilder readable = new StringBuilder(page);
    parts.forEach((name, value) -> readable.append('\n').append(name).append('=').append(value));
    CRC32 crc = new CRC32();
    crc.update(readable.toString().getBytes(StandardCharsets.UTF_8));
    return String.format("%08x", crc.getValue());
  }

  // Some messengers end an address at a plus and read an asterisk as a sign for bold text.
  private static String encoded(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20").replace("*", "%2A");
  }
}
