package org.fluxgate.studio.admin.monitoring;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.fluxgate.studio.admin.service.RuleService;
import org.junit.jupiter.api.Test;

class LiveTrafficServiceTest {
  @Test
  void usesOneCacheAcrossViewersForTwoSeconds() {
    Clock clock = mock(Clock.class);
    when(clock.instant()).thenAnswer(invocation -> Instant.ofEpochMilli(clock.millis()));
    when(clock.millis()).thenReturn(1000L);
    MongoLiveRollupStore store = mock(MongoLiveRollupStore.class);
    when(store.read(anyLong())).thenReturn(new LiveTrafficResponse(1000, 5000, List.of()));
    var service = new LiveTrafficService(store, clock, true);
    assertThat(service.live()).isSameAs(service.live());
    when(clock.millis()).thenReturn(2999L);
    service.live();
    verify(store, times(1)).read(anyLong());
    when(clock.millis()).thenReturn(3000L);
    service.live();
    verify(store, times(2)).read(anyLong());
  }

  @Test
  void disabledFeatureReadsNothingAndSchedulerHandlesTransientFailure() {
    var store = mock(MongoLiveRollupStore.class);
    var rules = mock(RuleService.class);
    var clock = Clock.fixed(Instant.ofEpochMilli(1000), ZoneOffset.UTC);
    assertThat(new LiveTrafficService(store, clock, false).live().windows()).isEmpty();
    new LiveRollupScheduler(store, rules, clock, false).aggregate();
    verifyNoInteractions(store, rules);
    when(rules.getAllRules()).thenReturn(List.of());
    doThrow(new IllegalStateException("raw-secret-must-not-be-logged"))
        .when(store)
        .recompute(1000, List.of());
    assertThatCode(() -> new LiveRollupScheduler(store, rules, clock, true).aggregate())
        .doesNotThrowAnyException();
    verify(store).recompute(1000, List.of());
  }
}
