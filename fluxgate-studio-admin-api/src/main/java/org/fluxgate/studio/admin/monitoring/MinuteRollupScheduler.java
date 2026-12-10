package org.fluxgate.studio.admin.monitoring;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

public class MinuteRollupScheduler {
  private static final Logger LOG = LoggerFactory.getLogger(MinuteRollupScheduler.class);
  private final MongoMinuteRollupStore store;
  private final Clock clock;

  public MinuteRollupScheduler(MongoMinuteRollupStore store, Clock clock) {
    this.store = store;
    this.clock = clock;
  }

  @Scheduled(fixedDelay = 5000)
  public void aggregate() {
    try {
      store.refresh(clock.millis());
    } catch (RuntimeException e) {
      LOG.warn("Minute rollup aggregation failed. Type {}", e.getClass().getSimpleName());
    }
  }
}
