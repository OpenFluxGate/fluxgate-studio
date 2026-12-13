package org.fluxgate.studio.admin.controller;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.util.List;
import org.fluxgate.studio.admin.monitoring.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LegacyRankingPrivacyTest {
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void maskingNeverDependsOnLiveRollupAvailabilityAndMissingKeysRemainUnknown(boolean enabled) {
    var service = mock(MonitoringService.class);
    when(service.topRejected(any(), isNull(), eq(20), eq(true)))
        .thenReturn(
            List.of(
                new RejectedKeyResponse("a", "fixture-client-identifier", false, 3, 1),
                new RejectedKeyResponse("a", null, false, 2, 1),
                new RejectedKeyResponse("a", " ", false, 1, 1)));
    String secret = enabled ? "test-only-legacy-fingerprint-secret-32-characters" : "";
    var controller =
        new MonitoringController(
            service, Clock.systemUTC(), new LiveRollupProperties(enabled, secret));
    var rows = controller.topRejected("1h", null, null, null, 20);
    assertThat(rows)
        .extracting(RejectedKeyResponse::key)
        .containsExactly("user:masked", "unknown", "unknown");
    assertThat(rows).allMatch(RejectedKeyResponse::masked);
    assertThat(rows.get(0).k())
        .isEqualTo(
            enabled
                ? new LivePrivacy(secret).rejectedFingerprint("a", "fixture-client-identifier")
                : null);
    assertThat(rows.get(1).k()).isNull();
    assertThat(rows.get(2).k()).isNull();
  }
}
