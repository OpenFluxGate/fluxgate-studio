package org.fluxgate.studio.admin.monitoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.bson.Document;
import org.fluxgate.studio.admin.dto.response.RuleResponse;

final class LiveWindowBuilder {
  private final String ruleSetId;
  private final long start;
  private final LivePrivacy privacy;
  private long allowed;
  private long rejected;
  private final Map<String, Document> keys = new HashMap<>();
  private final Map<String, Document> endpoints = new HashMap<>();
  private final List<Document> samples = new ArrayList<>();

  LiveWindowBuilder(String ruleSetId, long start, LivePrivacy privacy) {
    this.ruleSetId = ruleSetId;
    this.start = start;
    this.privacy = privacy;
  }

  void add(Document event, RuleResponse rule) {
    boolean allow = Boolean.TRUE.equals(event.getBoolean("allowed"));
    if (allow) allowed++;
    else rejected++;
    LivePrivacy.Identity identity = privacy.identify(event, rule);
    Document key =
        keys.computeIfAbsent(
            identity.k(),
            k ->
                new Document("k", k)
                    .append("kind", identity.kind())
                    .append("label", identity.label())
                    .append("allowed", 0L)
                    .append("rejected", 0L)
                    .append("minRemaining", null)
                    .append("capacity", identity.capacity()));
    increment(key, allow ? "allowed" : "rejected");
    if (event.get("remainingTokens") instanceof Number n) {
      Long previous = (Long) key.get("minRemaining");
      key.put("minRemaining", previous == null ? n.longValue() : Math.min(previous, n.longValue()));
    }
    String path = LivePrivacy.endpoint(LivePrivacy.text(event, "endpoint"));
    String method = LivePrivacy.method(LivePrivacy.text(event, "method"));
    Document endpoint =
        endpoints.computeIfAbsent(
            method + " " + path,
            ignored ->
                new Document("path", path)
                    .append("method", method)
                    .append("allowed", 0L)
                    .append("rejected", 0L));
    increment(endpoint, allow ? "allowed" : "rejected");
    if (samples.size() < 100) {
      samples.add(
          new Document("timestamp", number(event, "timestamp"))
              .append("k", identity.k())
              .append("kind", identity.kind())
              .append("allowed", allow)
              .append(
                  "remainingTokens",
                  event.get("remainingTokens") instanceof Number n ? n.longValue() : null)
              .append("capacity", identity.capacity()));
    }
  }

  Document finish(long now) {
    List<Document> top = keys.values().stream().sorted(ranking("k")).limit(20).toList();
    Set<String> kept = top.stream().map(d -> d.getString("k")).collect(Collectors.toSet());
    long keptAllowed = top.stream().mapToLong(d -> number(d, "allowed")).sum();
    long keptRejected = top.stream().mapToLong(d -> number(d, "rejected")).sum();
    Document id =
        new Document("source", "events")
            .append("instance", "studio-events")
            .append("ruleSetId", ruleSetId)
            .append("windowStart", start);
    return new Document("_id", id)
        .append("schemaVersion", 1)
        .append("source", "events")
        .append("instance", "studio-events")
        .append("ruleSetId", ruleSetId)
        .append("windowStart", start)
        .append("windowMillis", 5000L)
        .append("allowed", allowed)
        .append("rejected", rejected)
        .append("keys", top)
        .append(
            "others",
            new Document("allowed", allowed - keptAllowed)
                .append("rejected", rejected - keptRejected))
        .append("endpoints", endpoints.values().stream().sorted(ranking("path")).limit(20).toList())
        .append("samples", samples.stream().filter(s -> kept.contains(s.getString("k"))).toList())
        .append("createdAt", new Date(now));
  }

  private static Comparator<Document> ranking(String field) {
    return Comparator.<Document>comparingLong(d -> number(d, "allowed") + number(d, "rejected"))
        .reversed()
        .thenComparing(d -> d.getString(field));
  }

  private static void increment(Document doc, String field) {
    doc.put(field, number(doc, field) + 1);
  }

  static long number(Document doc, String field) {
    return doc.get(field) instanceof Number n ? n.longValue() : 0;
  }
}
