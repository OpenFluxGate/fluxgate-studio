package org.fluxgate.studio.mcp.tools.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.ToolArguments;
import org.fluxgate.studio.mcp.tool.ToolErrorCode;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.fluxgate.studio.mcp.upstream.MonitoringClient;
import org.junit.jupiter.api.Test;

/**
 * The time range rule without any server around it and with a clock that stands still, so that
 * every bound can be met exactly. The arguments pass the same check that the runner applies before
 * the body of a tool sees them.
 */
class MonitoringRangeTest {

  private static final Instant NOW = Instant.parse("2026-12-25T07:20:47.629954710Z");
  private static final Instant NOW_MILLIS = Instant.parse("2026-12-25T07:20:47.629Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final Instant FETCHED = Instant.parse("2026-12-25T07:20:48.001Z");

  private static Map<String, Object> raw(Object... namesAndValues) {
    Map<String, Object> raw = new LinkedHashMap<>();
    for (int i = 0; i < namesAndValues.length; i += 2) {
      raw.put((String) namesAndValues[i], namesAndValues[i + 1]);
    }
    return raw;
  }

  private static MonitoringRange resolve(Object... namesAndValues) {
    return MonitoringRange.resolve(
        ToolArguments.validate(MonitoringRange.arguments(), raw(namesAndValues)), CLOCK);
  }

  private static void assertRefused(String argument, String message, Object... namesAndValues) {
    assertThatThrownBy(() -> resolve(namesAndValues))
        .as("a refusal for %s", raw(namesAndValues))
        .isInstanceOfSatisfying(
            ToolFailure.class,
            failure -> {
              assertThat(failure.code()).isEqualTo(ToolErrorCode.INVALID_ARGUMENT);
              assertThat(failure.argument()).isEqualTo(argument);
              assertThat(failure.getMessage()).isEqualTo(message);
              assertThat(failure.upstreamStatus()).isNull();
            });
  }

  // The sentence of a refusal starts with the name of the argument it is about.
  private static void assertRefusedWith(String message, Object... namesAndValues) {
    assertRefused(message.substring(0, message.indexOf(' ')), message, namesAndValues);
  }

  private static ResultMeta.Range computed(MonitoringRange range) {
    return range.computed(ResultMeta.of("GET /api/unit", FETCHED)).range();
  }

  @Test
  void theThreeArgumentsAreDeclaredInTheOrderWindowFromTo() {
    List<ArgumentSpec> declared = MonitoringRange.arguments();

    assertThat(declared).extracting(ArgumentSpec::name).containsExactly("window", "from", "to");
    assertThat(declared)
        .extracting(ArgumentSpec::kind)
        .containsExactly(
            ArgumentSpec.Kind.CHOICE, ArgumentSpec.Kind.TIMESTAMP, ArgumentSpec.Kind.TIMESTAMP);
    assertThat(declared).noneMatch(ArgumentSpec::isRequired);
    assertThat(declared.get(0).schema().get("enum"))
        .isEqualTo(List.of("5m", "15m", "1h", "6h", "24h"));
    assertThat(declared)
        .as("a client that fills in defaults must not send a window next to from and to")
        .noneMatch(argument -> argument.schema().containsKey("default"));
    assertThat(declared.get(0).description())
        .contains("When window, from and to are all left out, the last hour is used.");
  }

  @Test
  void withoutAnyArgumentTheRangeIsTheLastHour() {
    MonitoringRange range = resolve();

    assertThat(range.window()).isEqualTo("1h");
    assertThat(range.query()).isEqualTo(MonitoringClient.Range.ofWindow("1h"));
    assertThat(range.query().fromMillis()).isNull();
    assertThat(range.query().toMillis()).isNull();
    assertThat(computed(range))
        .as("the end is the time of the clock in milliseconds, the start one window earlier")
        .isEqualTo(new ResultMeta.Range(NOW_MILLIS.minus(Duration.ofHours(1)), NOW_MILLIS, "1h"));
  }

  @Test
  void everyWindowIsSentAsItsCodeAndHasItsOwnLength() {
    Map<String, Duration> lengths = new LinkedHashMap<>();
    lengths.put("5m", Duration.ofMinutes(5));
    lengths.put("15m", Duration.ofMinutes(15));
    lengths.put("1h", Duration.ofHours(1));
    lengths.put("6h", Duration.ofHours(6));
    lengths.put("24h", Duration.ofHours(24));

    for (Map.Entry<String, Duration> window : lengths.entrySet()) {
      MonitoringRange range = resolve("window", window.getKey());
      assertThat(range.window()).isEqualTo(window.getKey());
      assertThat(range.query())
          .as("only the code goes out for %s", window.getKey())
          .isEqualTo(new MonitoringClient.Range(window.getKey(), null, null));
      ResultMeta.Range computed = computed(range);
      assertThat(computed.to()).isEqualTo(NOW_MILLIS);
      assertThat(Duration.between(computed.from(), computed.to())).isEqualTo(window.getValue());
      assertThat(computed.window()).isEqualTo(window.getKey());
    }
  }

  @Test
  void aWindowThatWasSentAsNullCountsAsNotSent() {
    Map<String, Object> raw = new HashMap<>();
    raw.put("window", null);
    raw.put("from", "2026-12-25T06:00:00Z");
    raw.put("to", "2026-12-25T07:00:00Z");

    MonitoringRange range =
        MonitoringRange.resolve(ToolArguments.validate(MonitoringRange.arguments(), raw), CLOCK);

    assertThat(range.window()).isNull();
  }

  @Test
  void twoTimesAreSentAsEpochMillisecondsWithoutAWindow() {
    MonitoringRange range =
        resolve("from", "2026-12-25T06:00:00.123456789Z", "to", "2026-12-25T07:00:00.999999999Z");

    assertThat(range.window()).isNull();
    assertThat(range.query())
        .as("digits beyond milliseconds are cut off, not rounded")
        .isEqualTo(MonitoringClient.Range.between(1798178400123L, 1798182000999L));
    assertThat(range.query().window()).isNull();
    assertThat(computed(range))
        .isEqualTo(
            new ResultMeta.Range(
                Instant.parse("2026-12-25T06:00:00.123Z"),
                Instant.parse("2026-12-25T07:00:00.999Z"),
                null));
  }

  @Test
  void aRangeThatTheAdminApiReportsReplacesTheOwnOneAndKeepsTheWindow() {
    Instant reportedFrom = Instant.parse("2026-12-25T06:20:40.000Z");
    Instant reportedTo = Instant.parse("2026-12-25T07:20:40.000Z");
    ResultMeta meta = ResultMeta.of("GET /api/unit", FETCHED).withTruncated(true);

    ResultMeta withWindow = resolve("window", "1h").reported(meta, reportedFrom, reportedTo);
    assertThat(withWindow.range()).isEqualTo(new ResultMeta.Range(reportedFrom, reportedTo, "1h"));
    assertThat(withWindow.truncated()).as("the rest of the origin block is kept").isTrue();
    assertThat(withWindow.source()).isEqualTo("GET /api/unit");
    assertThat(withWindow.fetchedAt()).isEqualTo(FETCHED);

    ResultMeta withTimes =
        resolve("from", "2026-12-25T06:00:00Z", "to", "2026-12-25T07:00:00Z")
            .reported(meta, reportedFrom, reportedTo);
    assertThat(withTimes.range()).isEqualTo(new ResultMeta.Range(reportedFrom, reportedTo, null));
  }

  @Test
  void aWindowTogetherWithATimeIsRefusedEvenWhenItIsOneHour() {
    String combined = "window " + MonitoringRange.COMBINED_RULE;
    assertThat(combined)
        .isEqualTo(
            "window cannot be combined with from and to. Send either window or both from and"
                + " to.");

    assertRefused(
        "window",
        combined,
        "window",
        "1h",
        "from",
        "2026-12-25T06:00:00Z",
        "to",
        "2026-12-25T07:00:00Z");
    assertRefused(
        "window",
        combined,
        "window",
        "24h",
        "from",
        "2026-12-25T06:00:00Z",
        "to",
        "2026-12-25T07:00:00Z");
    assertRefused("window", combined, "window", "5m", "from", "2026-12-25T06:00:00Z");
    assertRefused("window", combined, "window", "6h", "to", "2026-12-25T07:00:00Z");
  }

  @Test
  void onlyOneOfTheTwoTimesIsRefusedWithTheNameOfTheMissingOne() {
    assertRefused("to", "to is required when from is given.", "from", "2026-12-25T06:00:00Z");
    assertRefused("from", "from is required when to is given.", "to", "2026-12-25T07:00:00Z");
  }

  @Test
  void theStartMustLieBeforeTheEndByAtLeastOneMillisecond() {
    String order = "from must be before to.";
    assertRefusedWith(order, "from", "2026-12-25T07:00:00Z", "to", "2026-12-25T06:00:00Z");
    assertRefusedWith(order, "from", "2026-12-25T06:00:00Z", "to", "2026-12-25T06:00:00Z");
    assertRefusedWith(
        order, "from", "2026-12-25T06:00:00.0001Z", "to", "2026-12-25T06:00:00.0009Z");

    MonitoringRange shortest =
        resolve("from", "2026-12-25T06:00:00.000Z", "to", "2026-12-25T06:00:00.001Z");
    assertThat(shortest.query())
        .isEqualTo(MonitoringClient.Range.between(1798178400000L, 1798178400001L));
  }

  @Test
  void theSpanIsAtMostTwentyFourHours() {
    MonitoringRange exact =
        resolve("from", "2026-12-24T07:00:00.000Z", "to", "2026-12-25T07:00:00.000Z");
    assertThat(exact.query().toMillis() - exact.query().fromMillis())
        .isEqualTo(Duration.ofHours(24).toMillis());

    String span = "from must be at most 24 hours before to.";
    assertRefusedWith(span, "from", "2026-12-24T06:59:59.999Z", "to", "2026-12-25T07:00:00.000Z");
    assertRefusedWith(span, "from", "1970-01-01T00:00:00Z", "to", "2026-12-25T07:00:00Z");
  }

  @Test
  void theEndMayLieSixtySecondsAheadOfTheClockAndNotOneMillisecondMore() {
    MonitoringRange atTheBound =
        resolve("from", "2026-12-25T07:00:00Z", "to", "2026-12-25T07:21:47.629Z");
    assertThat(atTheBound.query().toMillis())
        .isEqualTo(NOW_MILLIS.plus(Duration.ofSeconds(60)).toEpochMilli());
    MonitoringRange belowTheNextMillisecond =
        resolve("from", "2026-12-25T07:00:00Z", "to", "2026-12-25T07:21:47.629999999Z");
    assertThat(belowTheNextMillisecond.query().toMillis()).isEqualTo(atTheBound.query().toMillis());
    assertThat(resolve("from", "2026-12-25T07:00:00Z", "to", "2026-12-25T07:20:47.629Z").query())
        .as("an end at the time of the clock")
        .isEqualTo(MonitoringClient.Range.between(1798182000000L, 1798183247629L));

    String future = "to must not be more than 60 seconds ahead of the current time.";
    assertRefusedWith(future, "from", "2026-12-25T07:00:00Z", "to", "2026-12-25T07:21:47.630Z");
    assertRefusedWith(future, "from", "2026-12-25T07:20:00Z", "to", "2026-12-25T07:30:47Z");
    assertRefusedWith(future, "from", "9999-12-31T00:00:00Z", "to", "9999-12-31T23:59:59.999Z");
  }

  @Test
  void theRulesAreCheckedInAFixedOrder() {
    assertRefusedWith(
        "from must be before to.", "from", "2027-06-01T00:00:00Z", "to", "2027-05-01T00:00:00Z");
    assertRefusedWith(
        "from must be at most 24 hours before to.",
        "from",
        "2027-05-01T00:00:00Z",
        "to",
        "2027-06-01T00:00:00Z");
  }

  @Test
  void theFormOfWhatIsSentCannotHoldBothAWindowAndTimes() {
    assertThatThrownBy(() -> new MonitoringClient.Range("1h", 1L, 2L))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new MonitoringClient.Range("1h", 1L, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new MonitoringClient.Range("1h", null, 2L))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new MonitoringClient.Range(null, 1L, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new MonitoringClient.Range(null, null, 2L))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new MonitoringClient.Range(null, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> MonitoringClient.Range.ofWindow(" "))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> MonitoringClient.Range.ofWindow(null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
