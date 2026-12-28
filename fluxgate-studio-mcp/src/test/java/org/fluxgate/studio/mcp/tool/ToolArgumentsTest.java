package org.fluxgate.studio.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The argument table. One declaration gives the published schema and the check, and every kind of
 * violation is a failure with the code for an invalid argument and the name of the argument.
 */
class ToolArgumentsTest {

  private static final List<ArgumentSpec> DECLARED =
      List.of(
          ArgumentSpec.string("needed", 16).required().description("Required text."),
          ArgumentSpec.string("text", 8).description("Optional text."),
          ArgumentSpec.string("code", 12)
              .pattern("^[A-Za-z0-9_-]{1,12}$", "must be 1 to 12 letters, digits or hyphens.")
              .description("Text with a pattern."),
          ArgumentSpec.integer("count", 1, 100).defaultValue(20).description("A number."),
          ArgumentSpec.integer("big", 0, Integer.MAX_VALUE).defaultValue(0).description("Wide."),
          ArgumentSpec.bool("flag").defaultValue(false).description("A switch."),
          ArgumentSpec.choice("window", "5m", "15m", "1h").defaultValue("1h").description("Enum."),
          ArgumentSpec.timestamp("from").description("A time."));

  private static Map<String, Object> with(String name, Object value) {
    Map<String, Object> arguments = new LinkedHashMap<>();
    arguments.put("needed", "yes");
    arguments.put(name, value);
    return arguments;
  }

  private static ToolFailure refused(Map<String, Object> arguments) {
    ToolFailure failure =
        catchThrowableOfType(ToolFailure.class, () -> ToolArguments.validate(DECLARED, arguments));
    assertThat(failure).as("a failure for %s", arguments).isNotNull();
    assertThat(failure.code()).isEqualTo(ToolErrorCode.INVALID_ARGUMENT);
    assertThat(failure.retryAfterSeconds()).isNull();
    assertThat(failure.upstreamStatus()).isNull();
    return failure;
  }

  private static void assertRefused(String name, Object value, String message) {
    ToolFailure failure = refused(with(name, value));
    assertThat(failure.argument()).as("argument for %s", value).isEqualTo(name);
    assertThat(failure.getMessage()).as("message for %s", value).isEqualTo(message);
  }

  @Test
  void defaultsAreAppliedAndOptionalValuesStayAbsent() {
    ToolArguments arguments = ToolArguments.validate(DECLARED, Map.of("needed", "yes"));

    assertThat(arguments.text("needed")).isEqualTo("yes");
    assertThat(arguments.text("text")).isNull();
    assertThat(arguments.text("code")).isNull();
    assertThat(arguments.integer("count")).isEqualTo(20);
    assertThat(arguments.integer("big")).isZero();
    assertThat(arguments.flag("flag")).isFalse();
    assertThat(arguments.text("window")).isEqualTo("1h");
    assertThat(arguments.timestamp("from")).isNull();
    assertThat(arguments.provided("needed")).isTrue();
    assertThat(arguments.provided("count")).isFalse();
    assertThat(arguments.provided("window")).isFalse();
  }

  @Test
  void validValuesOfEveryKindAreReadInTheirOwnType() {
    Map<String, Object> sent = new LinkedHashMap<>();
    sent.put("needed", "yes");
    sent.put("text", "한글 text");
    sent.put("code", "a_b-9");
    sent.put("count", 100);
    sent.put("big", 2147483647L);
    sent.put("flag", true);
    sent.put("window", "5m");
    sent.put("from", "2026-12-25T01:00:00.123456789Z");
    ToolArguments arguments = ToolArguments.validate(DECLARED, sent);

    assertThat(arguments.text("text")).isEqualTo("한글 text");
    assertThat(arguments.text("code")).isEqualTo("a_b-9");
    assertThat(arguments.integer("count")).isEqualTo(100);
    assertThat(arguments.integer("big")).isEqualTo(Integer.MAX_VALUE);
    assertThat(arguments.flag("flag")).isTrue();
    assertThat(arguments.text("window")).isEqualTo("5m");
    assertThat(arguments.timestamp("from"))
        .isEqualTo(Instant.parse("2026-12-25T01:00:00.123456789Z"));
    assertThat(arguments.provided("window")).isTrue();
  }

  @Test
  void aJsonNullForAnOptionalArgumentCountsAsAbsentAndForARequiredOneAsMissing() {
    Map<String, Object> sent = new HashMap<>();
    sent.put("needed", "yes");
    sent.put("text", null);
    sent.put("count", null);
    ToolArguments arguments = ToolArguments.validate(DECLARED, sent);
    assertThat(arguments.text("text")).isNull();
    assertThat(arguments.integer("count")).isEqualTo(20);
    assertThat(arguments.provided("count")).isFalse();

    Map<String, Object> missing = new HashMap<>();
    missing.put("needed", null);
    ToolFailure failure = refused(missing);
    assertThat(failure.argument()).isEqualTo("needed");
    assertThat(failure.getMessage()).isEqualTo("needed is required.");
    assertThat(refused(Map.of()).argument()).isEqualTo("needed");
    assertThat(refused(null).argument()).isEqualTo("needed");
  }

  @Test
  void anUnknownArgumentIsRefusedWithItsCleanedNameAndTheAcceptedNames() {
    ToolFailure failure = refused(with("verbose", true));
    assertThat(failure.argument()).isEqualTo("verbose");
    assertThat(failure.getMessage())
        .isEqualTo(
            "Unknown argument. This tool accepts: needed, text, code, count, big, flag, window,"
                + " from.");

    ToolFailure odd = refused(with("line\nbreak" + "x".repeat(100), 1));
    assertThat(odd.argument()).startsWith("line break").hasSize(65).endsWith("\u2026");

    ToolFailure none =
        catchThrowableOfType(
            ToolFailure.class, () -> ToolArguments.validate(List.of(), Map.of("a", 1)));
    assertThat(none.getMessage()).isEqualTo("This tool takes no arguments.");
    assertThat(none.argument()).isEqualTo("a");
  }

  @Test
  void aValueOfTheWrongJsonTypeIsRefused() {
    assertRefused("text", 5, "text must be a string.");
    assertRefused("text", true, "text must be a string.");
    assertRefused("text", List.of("a"), "text must be a string.");
    assertRefused("text", Map.of("a", "b"), "text must be a string.");
    assertRefused("count", "5", "count must be an integer between 1 and 100.");
    assertRefused("count", true, "count must be an integer between 1 and 100.");
    assertRefused("count", List.of(5), "count must be an integer between 1 and 100.");
    assertRefused("flag", "true", "flag must be true or false.");
    assertRefused("flag", 1, "flag must be true or false.");
    assertRefused("window", 5, "window must be one of: 5m, 15m, 1h.");
  }

  @Test
  void stringsAreCheckedForLengthAndPattern() {
    assertRefused("text", "", "text must not be empty.");
    assertRefused("text", "123456789", "text must be at most 8 characters long.");
    assertRefused("code", "a b", "code must be 1 to 12 letters, digits or hyphens.");
    assertRefused("code", "../x", "code must be 1 to 12 letters, digits or hyphens.");
    assertRefused("window", "2h", "window must be one of: 5m, 15m, 1h.");
    assertRefused("window", "1H", "window must be one of: 5m, 15m, 1h.");

    // Length counts code points, so eight characters outside the basic plane still fit.
    String eight = "\ud83d\ude00".repeat(8);
    assertThat(ToolArguments.validate(DECLARED, with("text", eight)).text("text")).isEqualTo(eight);
  }

  @Test
  void aTextThatCleaningWouldChangeIsRefusedWithTheReason() {
    String blank = "text must not be blank.";
    assertRefused("text", " ", blank);
    assertRefused("text", "\t\n ", blank);
    String edges = "text must not start or end with white space.";
    assertRefused("text", " a", edges);
    assertRefused("text", "a ", edges);
    assertRefused("text", "a\n", edges);
    assertRefused("text", "\u2003a", edges);
    String hidden = "text must not contain control or invisible characters.";
    assertRefused("text", "a\nb", hidden);
    assertRefused("text", "a\u0000b", hidden);
    assertRefused("text", "a\u2028b", hidden);
    assertRefused("text", "a\ud800b", hidden);
    assertRefused("text", "a\u200bb", hidden);
    assertRefused("text", "\u202eab", hidden);
    assertRefused("text", "\ufeff", hidden);

    assertThat(ToolArguments.validate(DECLARED, with("text", "a b  c")).text("text"))
        .as("blanks inside a text stay as they are")
        .isEqualTo("a b  c");
  }

  @Test
  void integersAreComparedExactlyWithoutAnyNarrowing() {
    String rule = "count must be an integer between 1 and 100.";
    assertRefused("count", 0, rule);
    assertRefused("count", 101, rule);
    assertRefused("count", -1, rule);
    assertRefused("count", 2.5, rule);
    assertRefused("count", 1e300, rule);
    assertRefused("count", Double.NaN, rule);
    assertRefused("count", Double.POSITIVE_INFINITY, rule);
    assertRefused("count", new BigDecimal("2.000000000000000000001"), rule);
    assertRefused("count", new BigDecimal("1e1000000000"), rule);
    assertRefused("count", new BigDecimal("1e-1000000000"), rule);
    assertRefused("count", 4294967301L, rule);

    // Two to the power 64 plus 5 would become 5 after a narrowing conversion.
    BigInteger wraps = BigInteger.TWO.pow(64).add(BigInteger.valueOf(5));
    assertRefused("count", wraps, rule);
    String wide = "big must be an integer between 0 and 2147483647.";
    assertRefused("big", wraps, wide);
    assertRefused("big", 2147483648L, wide);
    assertRefused("big", BigInteger.TWO.pow(32).add(BigInteger.valueOf(7)), wide);
    assertRefused("big", -1, wide);
    assertRefused("big", new BigDecimal(wraps), wide);
    assertRefused("big", wraps.doubleValue(), wide);

    assertThat(ToolArguments.validate(DECLARED, with("count", 2.0)).integer("count")).isEqualTo(2);
    assertThat(ToolArguments.validate(DECLARED, with("count", 1e2)).integer("count"))
        .isEqualTo(100);
    assertThat(
            ToolArguments.validate(DECLARED, with("count", new BigDecimal("7.000")))
                .integer("count"))
        .isEqualTo(7);
    assertThat(
            ToolArguments.validate(DECLARED, with("count", BigInteger.valueOf(42)))
                .integer("count"))
        .isEqualTo(42);
    assertThat(ToolArguments.validate(DECLARED, with("count", (short) 3)).integer("count"))
        .isEqualTo(3);
    assertThat(ToolArguments.validate(DECLARED, with("count", 5.0f)).integer("count")).isEqualTo(5);
  }

  @Test
  void timestampsMustBeIsoTextsInUtc() {
    String rule =
        "from must be an ISO 8601 time in UTC that ends with Z or +00:00, such as"
            + " 2026-12-25T01:00:00Z.";
    assertRefused("from", 1798183077848L, rule);
    assertRefused("from", "yesterday", rule);
    assertRefused("from", "2026-12-25", rule);
    assertRefused("from", "2026-12-25T01:00:00", rule);
    assertRefused("from", "2026-12-25T01:00:00+09:00", rule);
    assertRefused("from", "2026-12-25T01:00:00-00:00", rule);
    assertRefused("from", "2026-12-25T01:00:00+0000", rule);
    assertRefused("from", "2026-13-25T01:00:00Z", rule);
    assertRefused("from", "+00:00", rule);
    assertRefused("from", "2026-12-25T01:00:00." + "1".repeat(40) + "Z", rule);
    assertRefused("from", "1969-12-31T23:59:59Z", "from must lie between the years 1970 and 9999.");
    assertRefused(
        "from", "+10000-01-01T00:00:00Z", "from must lie between the years 1970 and 9999.");

    for (String utc :
        List.of("2026-12-25T01:00:00Z", "2026-12-25T01:00:00z", "2026-12-25T01:00:00+00:00")) {
      assertThat(ToolArguments.validate(DECLARED, with("from", utc)).timestamp("from"))
          .as("the time %s", utc)
          .isEqualTo(Instant.parse("2026-12-25T01:00:00Z"));
    }
  }

  @Test
  void theFirstViolationInTheOrderOfTheDeclarationsIsReported() {
    Map<String, Object> sent = new LinkedHashMap<>();
    sent.put("from", "nonsense");
    sent.put("count", 1000);
    sent.put("needed", "yes");
    assertThat(refused(sent).argument()).isEqualTo("count");

    sent.put("zzz", 1);
    assertThat(refused(sent).argument()).isEqualTo("zzz");
  }

  @Test
  void aBodyThatAsksForAnArgumentItDidNotDeclareIsAMistakeInTheServer() {
    ToolArguments arguments = ToolArguments.validate(DECLARED, Map.of("needed", "yes"));
    assertThatThrownBy(() -> arguments.text("nope")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> arguments.integer("needed"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> arguments.flag("count")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> arguments.timestamp("window"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> arguments.provided("nope"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void thePublishedSchemaComesFromTheSameDeclarations() {
    assertThat(DECLARED.get(0).schema())
        .containsExactly(
            Map.entry("type", "string"),
            Map.entry("minLength", 1),
            Map.entry("maxLength", 16),
            Map.entry("description", "Required text."));
    assertThat(DECLARED.get(2).schema())
        .containsEntry("pattern", "^[A-Za-z0-9_-]{1,12}$")
        .containsEntry("maxLength", 12);
    assertThat(DECLARED.get(3).schema())
        .containsExactly(
            Map.entry("type", "integer"),
            Map.entry("minimum", 1),
            Map.entry("maximum", 100),
            Map.entry("default", 20),
            Map.entry("description", "A number."));
    assertThat(DECLARED.get(5).schema())
        .containsExactly(
            Map.entry("type", "boolean"),
            Map.entry("default", false),
            Map.entry("description", "A switch."));
    assertThat(DECLARED.get(6).schema())
        .containsExactly(
            Map.entry("type", "string"),
            Map.entry("enum", List.of("5m", "15m", "1h")),
            Map.entry("default", "1h"),
            Map.entry("description", "Enum."));
    assertThat(DECLARED.get(7).schema())
        .containsExactly(
            Map.entry("type", "string"),
            Map.entry("format", "date-time"),
            Map.entry("maxLength", 40),
            Map.entry("description", "A time."));
  }

  @Test
  void aDeclarationThatBreaksItsOwnRulesIsRefusedWhenItIsWritten() {
    assertThatThrownBy(() -> ArgumentSpec.string("Bad_name", 5))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ArgumentSpec.string("text", 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ArgumentSpec.integer("count", 5, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ArgumentSpec.choice("window"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ArgumentSpec.integer("count", 1, 5).defaultValue(9))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ArgumentSpec.choice("window", "5m").defaultValue("1h"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ArgumentSpec.timestamp("from").defaultValue("2026-12-25T01:00:00Z"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ArgumentSpec.integer("count", 1, 5).pattern("x", "y"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(ArgumentSpec.integer("count", 1, 5).defaultValue(3).required().defaultValue())
        .isNull();
    assertThat(ArgumentSpec.integer("count", 1, 5).required().defaultValue(3).isRequired())
        .isFalse();
  }
}
