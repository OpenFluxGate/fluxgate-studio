package org.fluxgate.studio.admin.monitoring;

import com.mongodb.MongoException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.fluxgate.studio.admin.dto.response.RuleResponse;
import org.fluxgate.studio.admin.exception.StorageConnectionException;

public class MongoLiveRollupStore {
  public static final String COLLECTION = "studio_live_rollup";
  private final MongoDatabase database;
  private final String eventCollection;
  private final long timeout;
  private final LivePrivacy privacy;

  public MongoLiveRollupStore(
      MongoDatabase database, String eventCollection, Duration timeout, LivePrivacy privacy) {
    this.database = database;
    this.eventCollection = eventCollection;
    this.timeout = timeout.toMillis();
    this.privacy = privacy;
  }

  public void ensureIndexes() {
    collection()
        .createIndex(
            Indexes.ascending("createdAt"), new IndexOptions().expireAfter(24L, TimeUnit.HOURS));
    collection()
        .createIndex(
            Indexes.compoundIndex(
                Indexes.ascending("windowStart"), Indexes.ascending("ruleSetId")));
  }

  public void recompute(long now, List<RuleResponse> rules) {
    Map<RuleIdentity, RuleResponse> byId = new HashMap<>();
    for (RuleResponse rule : rules)
      byId.put(new RuleIdentity(LivePrivacy.normalizeRuleSet(rule.ruleSetId()), rule.id()), rule);
    long end = Math.floorDiv(now, 5000) * 5000;
    try {
      for (long start = end - 15000; start < end; start += 5000) {
        Map<String, LiveWindowBuilder> builders = new LinkedHashMap<>();
        final long window = start;
        for (RuleResponse rule : rules)
          builders.computeIfAbsent(
              LivePrivacy.normalizeRuleSet(rule.ruleSetId()),
              id -> new LiveWindowBuilder(id, window, privacy));
        for (Document old :
            collection()
                .find(Filters.and(Filters.eq("source", "events"), Filters.eq("windowStart", start)))
                .maxTime(timeout, TimeUnit.MILLISECONDS)) {
          String id = old.getString("ruleSetId");
          builders.computeIfAbsent(id, ignored -> new LiveWindowBuilder(id, window, privacy));
        }
        try (var cursor =
            database
                .getCollection(eventCollection)
                .find(
                    Filters.and(
                        Filters.gte("timestamp", start), Filters.lt("timestamp", start + 5000)))
                .projection(
                    Projections.include(
                        "timestamp",
                        "ruleSetId",
                        "ruleId",
                        "clientIp",
                        "userId",
                        "apiKey",
                        "allowed",
                        "remainingTokens",
                        "endpoint",
                        "method"))
                .sort(Sorts.ascending("timestamp"))
                .maxTime(timeout, TimeUnit.MILLISECONDS)
                .iterator()) {
          while (cursor.hasNext()) {
            Document event = cursor.next();
            String id = LivePrivacy.text(event, "ruleSetId");
            if (id.isBlank()) id = "unassigned";
            builders
                .computeIfAbsent(id, name -> new LiveWindowBuilder(name, window, privacy))
                .add(event, byId.get(new RuleIdentity(id, event.getString("ruleId"))));
          }
        }
        for (LiveWindowBuilder builder : builders.values()) merge(builder.finish(now));
      }
    } catch (MongoException e) {
      throw unavailable(e);
    }
  }

  private record RuleIdentity(String ruleSetId, String ruleId) {}

  private void merge(Document doc) {
    database
        .aggregate(
            List.of(
                new Document("$documents", new Document("$literal", List.of(doc))),
                new Document(
                    "$merge",
                    new Document("into", COLLECTION)
                        .append("on", "_id")
                        .append("whenMatched", "replace")
                        .append("whenNotMatched", "insert"))))
        .maxTime(timeout, TimeUnit.MILLISECONDS)
        .toCollection();
  }

  public LiveTrafficResponse read(long now) {
    long end = Math.floorDiv(now, 5000) * 5000;
    try {
      List<Document> docs =
          collection()
              .find(
                  Filters.and(
                      Filters.eq("schemaVersion", 1),
                      Filters.eq("windowMillis", 5000),
                      Filters.in("source", "events", "starter"),
                      Filters.gte("windowStart", end - 60000),
                      Filters.lt("windowStart", end)))
              .sort(Sorts.ascending("windowStart", "ruleSetId", "instance"))
              .maxTime(timeout, TimeUnit.MILLISECONDS)
              .into(new ArrayList<>());
      Map<String, Boolean> starter = new HashMap<>();
      for (Document doc : docs)
        if ("starter".equals(doc.getString("source")))
          starter.put(doc.getString("ruleSetId"), true);
      return new LiveTrafficResponse(
          now,
          5000,
          docs.stream()
              .filter(
                  d ->
                      "starter".equals(d.getString("source"))
                          == starter.getOrDefault(d.getString("ruleSetId"), false))
              .map(LiveTrafficResponse::window)
              .toList());
    } catch (MongoException e) {
      throw unavailable(e);
    }
  }

  private MongoCollection<Document> collection() {
    if (database == null)
      throw new StorageConnectionException(
          "MongoDB", "live rollups need the FluxGate Mongo connection");
    return database.getCollection(COLLECTION);
  }

  private static StorageConnectionException unavailable(MongoException cause) {
    return new StorageConnectionException("MongoDB", "live rollup query failed", cause);
  }
}
