package org.fluxgate.studio.mcp.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** Text of others inside a log line, and what a reader of the line gets back. */
class QuotedTextTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void theCharactersThatCouldEndAValueOrStartAPairAreWrittenAsEscapes() {
    assertThat(QuotedText.of("plain text", 50)).isEqualTo("\"plain text\"");
    assertThat(QuotedText.of("a\"b\\c=d", 50)).isEqualTo("\"a\\u0022b\\u005cc\\u003dd\"");
    assertThat(QuotedText.of("", 50)).isEqualTo("\"\"");
  }

  @Test
  void theLimitCountsTheCharactersOfTheTextAndNotTheEscapes() {
    assertThat(QuotedText.of("====", 4)).isEqualTo("\"" + "\\u003d".repeat(4) + "\"");
    assertThat(QuotedText.of("=====", 4))
        .isEqualTo("\"" + "\\u003d".repeat(4) + TextSanitizer.CUT_MARK + "\"");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "x\" outcome=\"ok",
        "ends with a backslash \\",
        "\\\" both \\\\\"",
        "\\u0022 an escape that somebody typed",
        "first\nsecond\u2028third\u0000",
        "\ud55c\uae00 \ud83d\ude00 lone \ud83d end",
        "{\"a\":[1,2]}, unknown=3"
      })
  void aQuotedTextIsTheJsonStringOfTheCleanedText(String text) {
    String quoted = QuotedText.of(text, 100);

    assertThat(JSON.readTree(quoted).asString()).isEqualTo(TextSanitizer.clean(text, 100));
    assertThat(quoted.substring(1, quoted.length() - 1)).doesNotContain("\"", "=", "\n");
  }
}
