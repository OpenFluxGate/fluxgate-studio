package org.fluxgate.studio.admin.config;

import com.mongodb.client.MongoDatabase;
import java.time.Clock;
import org.fluxgate.spring.autoconfigure.FluxgateMongoClientHolder;
import org.fluxgate.studio.admin.monitoring.LivePrivacy;
import org.fluxgate.studio.admin.monitoring.LiveRollupProperties;
import org.fluxgate.studio.admin.monitoring.LiveRollupScheduler;
import org.fluxgate.studio.admin.monitoring.LiveTrafficService;
import org.fluxgate.studio.admin.monitoring.MongoLiveRollupStore;
import org.fluxgate.studio.admin.monitoring.MonitoringProperties;
import org.fluxgate.studio.admin.service.RuleService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(LiveRollupProperties.class)
public class LiveRollupConfig {
  @Bean
  public MongoLiveRollupStore liveRollupStore(
      ObjectProvider<FluxgateMongoClientHolder> clients,
      @Value("${fluxgate.mongo.database:fluxgate}") String ruleDatabase,
      MonitoringProperties monitoring,
      LiveRollupProperties live) {
    FluxgateMongoClientHolder holder = clients.getIfAvailable();
    String name =
        monitoring.eventDatabase() == null || monitoring.eventDatabase().isBlank()
            ? ruleDatabase
            : monitoring.eventDatabase();
    MongoDatabase database = holder == null ? null : holder.getClient().getDatabase(name);
    return new MongoLiveRollupStore(
        database,
        monitoring.eventCollection(),
        monitoring.queryTimeout(),
        live.enabled() ? new LivePrivacy(live.fingerprintSecret()) : null);
  }

  @Bean
  public LiveTrafficService liveTrafficService(
      MongoLiveRollupStore store, Clock clock, LiveRollupProperties live) {
    return new LiveTrafficService(store, clock, live.enabled());
  }

  @Bean
  public LiveRollupScheduler liveRollupScheduler(
      MongoLiveRollupStore store, RuleService rules, Clock clock, LiveRollupProperties live) {
    return new LiveRollupScheduler(store, rules, clock, live.enabled());
  }

  @Bean
  public ApplicationRunner liveRollupIndexes(
      MongoLiveRollupStore store, LiveRollupProperties live) {
    return args -> {
      if (live.enabled()) store.ensureIndexes();
    };
  }
}
