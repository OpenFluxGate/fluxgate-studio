package org.fluxgate.studio.admin.monitoring;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

public class LiveTrafficService {
  private final MongoLiveRollupStore store;
  private final Clock clock;
  private final boolean enabled;
  private final TtlCache cache;

  public LiveTrafficService(MongoLiveRollupStore store, Clock clock, boolean enabled) {
    this.store = store;
    this.clock = clock;
    this.enabled = enabled;
    this.cache = new TtlCache(Duration.ofSeconds(2), clock);
  }

  public LiveTrafficResponse live() {
    return cache.get(
        "live",
        () ->
            enabled
                ? store.read(clock.millis())
                : new LiveTrafficResponse(clock.millis(), 5000, List.of()));
  }
}
