package org.fluxgate.studio.admin.monitoring;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.fluxgate.studio.admin.dto.response.RuleResponse;
import org.fluxgate.studio.admin.exception.InvalidRuleException;
import org.fluxgate.studio.admin.exception.StorageConnectionException;
import org.fluxgate.studio.admin.service.RuleService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Aggregates decision history for the console overview, trend chart and top rejected keys. */
@Service
public class MonitoringService {

  static final int TREND_POINTS = 12;
  static final int MAX_TOP_KEYS = 100;
  static final int MAX_LISTED_RULE_SETS = 256;
  private static final Logger LOG = LoggerFactory.getLogger(MonitoringService.class);
  private static final long DAY_MILLIS = Duration.ofDays(1).toMillis();

  private final MongoEventStore store;
  private final MongoEventStore overviewStore;
  private final RuleService ruleService;
  private final TtlCache cache;
  private boolean listAvailable = true;

  public MonitoringService(
      MongoEventStore store,
      RuleService ruleService,
      MonitoringProperties properties,
      Clock clock) {
    this(store, ruleService, properties, clock, store);
  }

  @Autowired
  public MonitoringService(
      MongoEventStore store,
      RuleService ruleService,
      MonitoringProperties properties,
      Clock clock,
      MongoMinuteRollupStore minuteStore) {
    this(store, ruleService, properties, clock, (MongoEventStore) minuteStore);
  }

  private MonitoringService(
      MongoEventStore store,
      RuleService ruleService,
      MonitoringProperties properties,
      Clock clock,
      MongoEventStore overviewStore) {
    this.store = store;
    this.overviewStore = overviewStore;
    this.ruleService = ruleService;
    this.cache = new TtlCache(properties.cacheTtl(), clock);
  }

  public OverviewResponse overview(MonitoringRange range) {
    if (MonitoringRange.CUSTOM.equals(range.label())) return computeOverview(range);
    return cache.get("overview:" + range.cacheKey(), () -> computeOverview(range));
  }

  public TimeseriesResponse timeseries(MonitoringRange range, String ruleSetId) {
    if (MonitoringRange.CUSTOM.equals(range.label())) return computeTimeseries(range, ruleSetId);
    return cache.get(
        "timeseries:" + range.cacheKey() + ":" + ruleSetId,
        () -> computeTimeseries(range, ruleSetId));
  }

  private TimeseriesResponse computeTimeseries(MonitoringRange range, String ruleSetId) {
    return new TimeseriesResponse(
        range.label(),
        range.from(),
        range.to(),
        range.bucketMillis(),
        fill(
            overviewStore.buckets(range.from(), range.to(), range.bucketMillis(), ruleSetId, null),
            range.from(),
            range.to(),
            range.bucketMillis()));
  }

  public List<RejectedKeyResponse> topRejected(
      MonitoringRange range, String ruleSetId, int limit, boolean revealKeys) {
    if (limit < 1 || limit > MAX_TOP_KEYS) {
      throw new InvalidRuleException("limit", "must be between 1 and " + MAX_TOP_KEYS);
    }
    List<RejectedKey> keys =
        cache.get(
            "top:" + range.cacheKey() + ":" + ruleSetId + ":" + limit,
            () -> store.topRejected(range.from(), range.to(), ruleSetId, limit));
    return keys.stream()
        .map(
            key ->
                new RejectedKeyResponse(
                    key.ruleSetId(),
                    revealKeys ? key.key() : KeyMasker.mask(key.key()),
                    !revealKeys,
                    key.rejected(),
                    key.lastRejectedAt()))
        .toList();
  }

  public static List<Bucket> fill(List<Bucket> sparse, long from, long to, long bucketMillis) {
    long start;
    long count;
    try {
      if (bucketMillis <= 0 || from >= to) {
        throw new ArithmeticException();
      }
      start = Math.subtractExact(from, Math.floorMod(from, bucketMillis));
      long span = Math.subtractExact(to, start);
      count = 1 + (span - 1) / bucketMillis;
      // One extra bucket is possible when the range begins between boundaries.
      if (count > MonitoringRange.MAX_BUCKETS + 1) {
        throw new ArithmeticException();
      }
    } catch (ArithmeticException e) {
      throw new InvalidRuleException("from", "invalid or excessive bucket range");
    }
    Map<Long, Bucket> byStart = new HashMap<>();
    for (Bucket bucket : sparse) {
      byStart.put(bucket.start(), bucket);
    }
    List<Bucket> filled = new ArrayList<>();
    for (long index = 0; index < count; index++) {
      filled.add(byStart.getOrDefault(start, new Bucket(start, 0, 0)));
      if (index + 1 < count) {
        start += bucketMillis;
      }
    }
    return filled;
  }

  static double rate(long rejected, long total) {
    return total == 0 ? 0 : (double) rejected / total;
  }

  private OverviewResponse computeOverview(MonitoringRange range) {
    long from = range.from();
    long to = range.to();
    long trendBucket = Math.max(1, range.lengthMillis() / TREND_POINTS);

    Map<String, RuleSetActivity> activity = new HashMap<>();
    long total = 0;
    long rejected = 0;
    for (RuleSetActivity entry : overviewStore.activityByRuleSet(from, to, null)) {
      total += entry.total();
      rejected += entry.rejected();
      if (entry.ruleSetId() != null) {
        activity.put(entry.ruleSetId(), entry);
      }
    }

    Map<String, Long> lastSeen = new HashMap<>(recentRuleSets(to - DAY_MILLIS, from));
    activity.forEach((id, entry) -> lastSeen.put(id, entry.lastDecisionAt()));

    Set<String> ids = new TreeSet<>(activity.keySet());
    ids.addAll(lastSeen.keySet());
    for (RuleResponse rule : ruleService.getAllRules()) {
      if (rule.ruleSetId() != null) {
        ids.add(rule.ruleSetId());
      }
    }

    Map<String, List<Bucket>> trends = overviewStore.bucketsByRuleSet(from, to, trendBucket);
    List<RuleSetSummary> summaries = new ArrayList<>();
    for (String id : ids) {
      RuleSetActivity entry = activity.get(id);
      long ruleSetTotal = entry == null ? 0 : entry.total();
      long ruleSetRejected = entry == null ? 0 : entry.rejected();
      List<Bucket> filled = fill(trends.getOrDefault(id, List.of()), from, to, trendBucket);
      List<Long> trend =
          filled.subList(Math.max(0, filled.size() - TREND_POINTS), filled.size()).stream()
              .map(Bucket::rejected)
              .toList();
      summaries.add(
          new RuleSetSummary(
              id,
              ruleSetTotal,
              ruleSetRejected,
              rate(ruleSetRejected, ruleSetTotal),
              lastSeen.get(id),
              trend));
    }
    summaries.sort(
        Comparator.comparingLong(RuleSetSummary::rejected)
            .reversed()
            .thenComparing(Comparator.comparingLong(RuleSetSummary::total).reversed())
            .thenComparing(RuleSetSummary::ruleSetId));
    return new OverviewResponse(
        range.label(), from, to, total, rejected, rate(rejected, total), summaries);
  }

  private Map<String, Long> recentRuleSets(long from, long to) {
    try {
      Map<String, Long> result = overviewStore.recentRuleSets(from, to, MAX_LISTED_RULE_SETS);
      listAvailability(true);
      return result;
    } catch (StorageConnectionException failure) {
      listAvailability(false);
      return Map.of();
    }
  }

  private synchronized void listAvailability(boolean available) {
    if (listAvailable != available) {
      listAvailable = available;
      LOG.info(available ? "OVERVIEW_RULE_SETS_READY" : "OVERVIEW_RULE_SETS_FALLBACK");
    }
  }
}
