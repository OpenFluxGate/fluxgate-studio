package org.fluxgate.studio.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DateTimeException;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The one output form of times, and reading the ISO texts that the Admin API sends. */
class TimesTest {

  @Test
  void aTimeIsWrittenInUtcWithExactlyThreeFractionDigits() {
    assertThat(Times.iso(Instant.ofEpochMilli(1798183077848L)))
        .isEqualTo("2026-12-25T07:17:57.848Z");
    assertThat(Times.iso(Instant.ofEpochMilli(0))).isEqualTo("1970-01-01T00:00:00.000Z");
    assertThat(Times.iso(Instant.parse("2026-12-25T07:21:03Z")))
        .isEqualTo("2026-12-25T07:21:03.000Z");
    assertThat(Times.iso(Instant.parse("2026-12-25T07:21:03.1Z")))
        .isEqualTo("2026-12-25T07:21:03.100Z");
  }

  @Test
  void digitsBeyondMillisecondsAreCutOffAndNotRounded() {
    assertThat(Times.iso(Instant.parse("2026-12-25T07:21:03.142982842Z")))
        .isEqualTo("2026-12-25T07:21:03.142Z");
    assertThat(Times.iso(Instant.parse("2026-12-31T23:59:59.999999999Z")))
        .isEqualTo("2026-12-31T23:59:59.999Z");
  }

  @Test
  void anIsoTextIsReadWithZeroToNineFractionDigits() {
    assertThat(Times.parseIso("2026-12-25T07:21:03Z"))
        .isEqualTo(Instant.ofEpochSecond(1798183263L));
    assertThat(Times.parseIso("2026-12-25T07:21:03.142082842Z"))
        .isEqualTo(Instant.ofEpochSecond(1798183263L, 142082842L));
    assertThat(Times.parseIso("2026-12-25T16:21:03+09:00"))
        .isEqualTo(Instant.ofEpochSecond(1798183263L));
    assertThatThrownBy(() -> Times.parseIso("yesterday")).isInstanceOf(DateTimeException.class);
    assertThatThrownBy(() -> Times.parseIso("")).isInstanceOf(DateTimeException.class);
  }
}
