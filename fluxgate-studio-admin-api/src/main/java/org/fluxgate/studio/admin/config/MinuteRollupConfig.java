package org.fluxgate.studio.admin.config;

import java.time.Clock;
import org.fluxgate.spring.autoconfigure.FluxgateMongoClientHolder;
import org.fluxgate.studio.admin.monitoring.MinuteRollupScheduler;
import org.fluxgate.studio.admin.monitoring.MongoEventStore;
import org.fluxgate.studio.admin.monitoring.MongoMinuteRollupStore;
import org.fluxgate.studio.admin.monitoring.MonitoringProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MinuteRollupConfig {
  @Bean
  public MongoMinuteRollupStore minuteRollupStore(
      ObjectProvider<FluxgateMongoClientHolder> clients,
      @Value("${fluxgate.mongo.database:fluxgate}") String ruleDatabase,
      MonitoringProperties monitoring,
      Clock clock,
      MongoEventStore raw) {
    var holder = clients.getIfAvailable();
    String name =
        monitoring.eventDatabase() == null || monitoring.eventDatabase().isBlank()
            ? ruleDatabase
            : monitoring.eventDatabase();
    return new MongoMinuteRollupStore(
        holder == null ? null : holder.getClient().getDatabase(name),
        monitoring.eventCollection(),
        monitoring.queryTimeout(),
        clock,
        raw);
  }

  @Bean
  public MinuteRollupScheduler minuteRollupScheduler(MongoMinuteRollupStore store, Clock clock) {
    return new MinuteRollupScheduler(store, clock);
  }

  @Bean
  public ApplicationRunner minuteRollupIndexes(MongoMinuteRollupStore store) {
    return args -> store.ensureIndexes();
  }
}
