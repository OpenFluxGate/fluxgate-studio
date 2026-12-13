package org.fluxgate.studio.admin.monitoring;

import com.mongodb.MongoException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.CountOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bson.Document;
import org.fluxgate.studio.admin.exception.StorageConnectionException;

public class MongoMinuteRollupStore extends MongoEventStore {
  public static final String COLLECTION = "studio_minute_rollup";
  private static final long MINUTE = 60000;
  private static final long BOUNDARY_GRACE = 15000;
  private final MongoDatabase database;
  private final String events;
  private final long timeout;
  private final Clock clock;
  private final MongoEventStore raw;
  private final TtlCache cache;
  private final ConcurrentSkipListSet<Long> pending = new ConcurrentSkipListSet<>();
  private final AtomicBoolean initialized = new AtomicBoolean();

  public MongoMinuteRollupStore(
      MongoDatabase database, String events, Duration timeout, Clock clock, MongoEventStore raw) {
    super(null, timeout);
    this.database = database;
    this.events = events;
    this.timeout = timeout.toMillis();
    this.clock = clock;
    this.raw = raw;
    this.cache = new TtlCache(Duration.ofSeconds(10), clock);
  }

  @Override
  public void ensureIndexes() {
    collection()
        .createIndex(
            Indexes.ascending("createdAt"), new IndexOptions().expireAfter(31L, TimeUnit.DAYS));
    collection().createIndex(Indexes.ascending("windowStart"));
  }

  public void refresh(long now) {
    long cut = aligned(now, MINUTE);
    if (initialized.compareAndSet(false, true)) {
      for (long start = cut - 48 * 60 * MINUTE; start < cut; start += MINUTE) pending.add(start);
    }
    for (long start = cut - 3 * MINUTE; start < cut; start += MINUTE) {
      recompute(start, now);
      pending.remove(start);
    }
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
    for (int count = 0; count < 120 && System.nanoTime() < deadline; count++) {
      Long start = pending.pollLast();
      if (start == null) break;
      try {
        if (collection()
                .find(Filters.eq("_id", markerId(start)))
                .maxTime(timeout, TimeUnit.MILLISECONDS)
                .first()
            == null) recompute(start, now);
      } catch (RuntimeException e) {
        pending.add(start);
        throw e;
      }
    }
  }

  public void recompute(long start, long now) {
    try {
      Document second =
          new Document("ruleSetId", "$ruleSetId")
              .append(
                  "at",
                  new Document(
                      "$subtract",
                      List.of("$timestamp", new Document("$mod", List.of("$timestamp", 1000)))));
      Document firstGroup =
          new Document("_id", second)
              .append("total", new Document("$sum", 1))
              .append("allowed", new Document("$sum", count(true)))
              .append("rejected", new Document("$sum", count(false)))
              .append("lastAt", new Document("$max", "$timestamp"));
      Document cell =
          new Document("at", "$_id.at")
              .append("total", "$total")
              .append("allowed", "$allowed")
              .append("rejected", "$rejected")
              .append("lastAt", "$lastAt");
      database
          .getCollection(events)
          .aggregate(
              List.of(
                  new Document(
                      "$match",
                      new Document(
                          "timestamp", new Document("$gte", start).append("$lt", start + MINUTE))),
                  new Document("$group", firstGroup),
                  new Document("$sort", new Document("_id.at", 1)),
                  new Document(
                      "$group",
                      new Document("_id", "$_id.ruleSetId")
                          .append("cells", new Document("$push", cell))),
                  new Document(
                      "$project",
                      new Document(
                              "_id",
                              new Document("ruleSetId", "$_id")
                                  .append("windowStart", literal(start)))
                          .append("ruleSetId", "$_id")
                          .append("windowStart", literal(start))
                          .append("schemaVersion", literal(1))
                          .append("cells", 1)
                          .append("createdAt", literal(new Date(now)))),
                  merge()))
          .maxTime(timeout, TimeUnit.MILLISECONDS)
          .toCollection();
      Document marker =
          new Document("_id", markerId(start))
              .append("schemaVersion", 1)
              .append("windowStart", start)
              .append("coverage", true)
              .append("createdAt", new Date(now));
      database
          .aggregate(List.of(new Document("$documents", literal(List.of(marker))), merge()))
          .maxTime(timeout, TimeUnit.MILLISECONDS)
          .toCollection();
    } catch (MongoException e) {
      throw unavailable(e);
    }
  }

  @Override
  public List<RuleSetActivity> activityByRuleSet(long from, long to, String key) {
    if (key != null) return raw.activityByRuleSet(from, to, key);
    Slice slice = slice(from, to, 0);
    Map<String, RuleSetActivity> result = new HashMap<>();
    for (Cell cell : slice.cells())
      addActivity(
          result,
          new RuleSetActivity(cell.ruleSetId(), cell.total(), cell.rejected(), cell.lastAt()));
    for (Span span : slice.raw())
      for (RuleSetActivity entry : raw.activityByRuleSet(span.from(), span.to(), null))
        addActivity(result, entry);
    return new ArrayList<>(result.values());
  }

  /**
   * Last decision time per rule set, grouped in MongoDB so no older cell reaches Java. Partial
   * seconds and the open minute come from raw events. Missing coverage fails the optional list
   * without changing coverage requirements for the requested overview range.
   */
  @Override
  public Map<String, Long> recentRuleSets(long from, long to, int limit) {
    Map<String, Long> result = new HashMap<>();
    if (from >= to) return result;
    long cut = aligned(clock.millis(), MINUTE);
    long first = Math.addExact(aligned(from, 1000), Math.floorMod(from, 1000) == 0 ? 0 : 1000);
    long end = aligned(Math.min(to, cut), 1000);
    List<Span> spans = new ArrayList<>();
    if (first >= end) {
      spans.add(new Span(from, to));
    } else {
      long firstMinute = aligned(first, MINUTE);
      long endMinute = aligned(end - 1, MINUTE) + MINUTE;
      try {
        long covered =
            collection()
                .countDocuments(
                    Filters.and(
                        Filters.eq("schemaVersion", 1),
                        Filters.eq("coverage", true),
                        Filters.gte("windowStart", firstMinute),
                        Filters.lt("windowStart", endMinute)),
                    new CountOptions().maxTime(timeout, TimeUnit.MILLISECONDS));
        if (covered < (endMinute - firstMinute) / MINUTE)
          throw new StorageConnectionException(
              "MongoDB", "minute rollups are warming for this range. Retry shortly");
        for (Document doc : lastDecisions(first, end, firstMinute, endMinute, limit))
          result.merge(doc.getString("_id"), number(doc, "lastAt"), Math::max);
      } catch (MongoException e) {
        throw unavailable(e);
      }
      if (from < first) spans.add(new Span(from, first));
      if (end < to) spans.add(new Span(end, to));
    }
    for (Span span : spans)
      raw.recentRuleSets(span.from(), span.to(), limit)
          .forEach((id, at) -> result.merge(id, at, Math::max));
    if (result.size() > limit)
      throw new StorageConnectionException("MongoDB", "recent rule set list exceeds the limit");
    return result;
  }

  private List<Document> lastDecisions(
      long first, long end, long firstMinute, long endMinute, int limit) {
    Document inRange =
        new Document(
            "$and",
            List.of(
                new Document("$gte", List.of("$$cell.at", first)),
                new Document("$lt", List.of("$$cell.at", end))));
    Document cells =
        new Document(
            "$filter",
            new Document("input", "$cells").append("as", "cell").append("cond", inRange));
    Document lastAt =
        new Document(
            "$max",
            new Document(
                "$map",
                new Document("input", cells).append("as", "cell").append("in", "$$cell.lastAt")));
    return collection()
        .aggregate(
            List.of(
                new Document(
                    "$match",
                    new Document("schemaVersion", 1)
                        .append(
                            "windowStart",
                            new Document("$gte", firstMinute).append("$lt", endMinute))
                        .append("ruleSetId", new Document("$type", "string"))),
                new Document(
                    "$project",
                    new Document("_id", 0).append("ruleSetId", 1).append("lastAt", lastAt)),
                new Document("$match", new Document("lastAt", new Document("$ne", null))),
                new Document(
                    "$group",
                    new Document("_id", "$ruleSetId")
                        .append("lastAt", new Document("$max", "$lastAt"))),
                new Document("$limit", limit + 1)))
        .maxTime(timeout, TimeUnit.MILLISECONDS)
        .into(new ArrayList<>());
  }

  @Override
  public List<Bucket> buckets(long from, long to, long bucketMillis, String ruleSetId, String key) {
    if (key != null) return raw.buckets(from, to, bucketMillis, ruleSetId, key);
    Slice slice = slice(from, to, bucketMillis);
    Map<Long, Bucket> result = new HashMap<>();
    for (Cell cell : slice.cells())
      if (ruleSetId == null || ruleSetId.equals(cell.ruleSetId()))
        addBucket(
            result, new Bucket(aligned(cell.at(), bucketMillis), cell.allowed(), cell.rejected()));
    for (Span span : slice.raw())
      for (Bucket bucket : raw.buckets(span.from(), span.to(), bucketMillis, ruleSetId, null))
        addBucket(result, bucket);
    return result.values().stream().sorted(Comparator.comparingLong(Bucket::start)).toList();
  }

  @Override
  public Map<String, List<Bucket>> bucketsByRuleSet(long from, long to, long bucketMillis) {
    Slice slice = slice(from, to, bucketMillis);
    Map<String, Map<Long, Bucket>> groups = new HashMap<>();
    for (Cell cell : slice.cells())
      if (cell.ruleSetId() != null)
        addBucket(
            groups.computeIfAbsent(cell.ruleSetId(), ignored -> new HashMap<>()),
            new Bucket(aligned(cell.at(), bucketMillis), cell.allowed(), cell.rejected()));
    for (Span span : slice.raw())
      raw.bucketsByRuleSet(span.from(), span.to(), bucketMillis)
          .forEach(
              (id, buckets) ->
                  buckets.forEach(
                      bucket ->
                          addBucket(
                              groups.computeIfAbsent(id, ignored -> new HashMap<>()), bucket)));
    Map<String, List<Bucket>> result = new HashMap<>();
    groups.forEach(
        (id, buckets) ->
            result.put(
                id,
                buckets.values().stream()
                    .sorted(Comparator.comparingLong(Bucket::start))
                    .toList()));
    return result;
  }

  private Slice slice(long from, long to, long bucketMillis) {
    long now = clock.millis();
    long cut = aligned(now, MINUTE);
    long first = Math.addExact(aligned(from, 1000), Math.floorMod(from, 1000) == 0 ? 0 : 1000);
    long end = aligned(Math.min(to, cut), 1000);
    if (first >= end) return new Slice(List.of(), List.of(new Span(from, to)));
    List<Cell> cells = new ArrayList<>();
    Set<Long> split = new HashSet<>();
    MinuteWindows windows = windows(aligned(first, MINUTE), aligned(end - 1, MINUTE) + MINUTE, now);
    for (Document doc : windows.documents()) {
      for (Document value : doc.getList("cells", Document.class, List.of())) {
        long at = number(value, "at");
        if (at < first || at >= end) continue;
        if (bucketMillis > 0 && aligned(at, bucketMillis) != aligned(at + 999, bucketMillis)) {
          split.add(at);
          continue;
        }
        cells.add(
            new Cell(
                doc.getString("ruleSetId"),
                at,
                number(value, "total"),
                number(value, "allowed"),
                number(value, "rejected"),
                number(value, "lastAt")));
      }
    }
    List<Span> spans = new ArrayList<>();
    if (from < first) spans.add(new Span(from, first));
    if (end < to) spans.add(new Span(end, to));
    if (windows.rawMinute() != null) spans.add(new Span(Math.max(first, windows.rawMinute()), end));
    for (long at : split) spans.add(new Span(at, at + 1000));
    spans.sort(Comparator.comparingLong(Span::from));
    List<Span> merged = new ArrayList<>();
    for (Span span : spans) {
      if (!merged.isEmpty() && merged.getLast().to() >= span.from()) {
        Span previous = merged.removeLast();
        merged.add(new Span(previous.from(), Math.max(previous.to(), span.to())));
      } else merged.add(span);
    }
    return new Slice(cells, merged);
  }

  private MinuteWindows windows(long from, long to, long now) {
    long cut = aligned(now, MINUTE);
    // Grace reads bypass the cache so missing coverage cannot outlive the grace period.
    if (now - cut < BOUNDARY_GRACE && from < cut && to > cut - MINUTE)
      return loadWindows(from, to, cut, true);
    return cache.get("minute:" + from + ":" + to, () -> loadWindows(from, to, cut, false));
  }

  private MinuteWindows loadWindows(long from, long to, long cut, boolean grace) {
    try {
      List<Document> docs =
          collection()
              .find(
                  Filters.and(
                      Filters.eq("schemaVersion", 1),
                      Filters.gte("windowStart", from),
                      Filters.lt("windowStart", to)))
              .maxTime(timeout, TimeUnit.MILLISECONDS)
              .into(new ArrayList<>());
      Set<Long> covered = new HashSet<>();
      for (Document doc : docs)
        if (Boolean.TRUE.equals(doc.getBoolean("coverage")))
          covered.add(number(doc, "windowStart"));
      Long rawMinute = null;
      boolean ready = true;
      for (long start = from; start < to; start += MINUTE)
        if (!covered.contains(start)) {
          if (pending.size() < 4320) pending.add(start);
          if (grace && start == cut - MINUTE) rawMinute = start;
          else ready = false;
        }
      if (rawMinute != null && !covered.contains(cut - 2 * MINUTE)) {
        // A recent earlier marker distinguishes writer lag from an uninitialized store.
        ready =
            ready
                && collection()
                        .find(
                            Filters.and(
                                Filters.eq("_id", markerId(cut - 2 * MINUTE)),
                                Filters.eq("schemaVersion", 1),
                                Filters.eq("coverage", true)))
                        .maxTime(timeout, TimeUnit.MILLISECONDS)
                        .first()
                    != null;
      }
      if (!ready)
        throw new StorageConnectionException(
            "MongoDB", "minute rollups are warming for this range. Retry shortly");
      Long missing = rawMinute;
      return new MinuteWindows(
          docs.stream()
              .filter(doc -> !Boolean.TRUE.equals(doc.getBoolean("coverage")))
              .filter(doc -> missing == null || number(doc, "windowStart") != missing)
              .toList(),
          missing);
    } catch (MongoException e) {
      throw unavailable(e);
    }
  }

  private MongoCollection<Document> collection() {
    if (database == null)
      throw new StorageConnectionException(
          "MongoDB", "minute rollups need the FluxGate Mongo connection");
    return database.getCollection(COLLECTION);
  }

  private static Document merge() {
    return new Document(
        "$merge",
        new Document("into", COLLECTION)
            .append("on", "_id")
            .append("whenMatched", "replace")
            .append("whenNotMatched", "insert"));
  }

  private static Document markerId(long start) {
    return new Document("kind", "coverage").append("windowStart", start);
  }

  private static Document literal(Object value) {
    return new Document("$literal", value);
  }

  private static Document count(boolean allowed) {
    return new Document("$cond", List.of(new Document("$eq", List.of("$allowed", allowed)), 1, 0));
  }

  private static long aligned(long value, long width) {
    return value - Math.floorMod(value, width);
  }

  private static long number(Document doc, String field) {
    return doc.get(field) instanceof Number n ? n.longValue() : 0;
  }

  private static StorageConnectionException unavailable(MongoException e) {
    return new StorageConnectionException("MongoDB", "minute rollup query failed", e);
  }

  private static void addActivity(Map<String, RuleSetActivity> result, RuleSetActivity entry) {
    RuleSetActivity previous = result.get(entry.ruleSetId());
    result.put(
        entry.ruleSetId(),
        previous == null
            ? entry
            : new RuleSetActivity(
                entry.ruleSetId(),
                previous.total() + entry.total(),
                previous.rejected() + entry.rejected(),
                Math.max(previous.lastDecisionAt(), entry.lastDecisionAt())));
  }

  private static void addBucket(Map<Long, Bucket> result, Bucket bucket) {
    Bucket previous = result.get(bucket.start());
    result.put(
        bucket.start(),
        previous == null
            ? bucket
            : new Bucket(
                bucket.start(),
                previous.allowed() + bucket.allowed(),
                previous.rejected() + bucket.rejected()));
  }

  private record Cell(
      String ruleSetId, long at, long total, long allowed, long rejected, long lastAt) {}

  private record Span(long from, long to) {}

  private record Slice(List<Cell> cells, List<Span> raw) {}

  private record MinuteWindows(List<Document> documents, Long rawMinute) {}
}
