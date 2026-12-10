package org.fluxgate.studio.admin.monitoring;

import java.time.Clock;
import org.fluxgate.studio.admin.service.RuleService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

public class LiveRollupScheduler {
  private static final Logger LOG = LoggerFactory.getLogger(LiveRollupScheduler.class);
  private final MongoLiveRollupStore store;
  private final RuleService rules;
  private final Clock clock;
  private final boolean enabled;

  public LiveRollupScheduler(
      MongoLiveRollupStore store, RuleService rules, Clock clock, boolean enabled) {
    this.store = store;
    this.rules = rules;
    this.clock = clock;
    this.enabled = enabled;
  }

  @Scheduled(fixedDelay = 5000)
  public void aggregate() {
    if (!enabled) return;
    try {
      store.recompute(clock.millis(), rules.getAllRules());
    } catch (RuntimeException e) {
      LOG.warn("Live rollup aggregation failed. Type {}", e.getClass().getSimpleName());
    }
  }
}
