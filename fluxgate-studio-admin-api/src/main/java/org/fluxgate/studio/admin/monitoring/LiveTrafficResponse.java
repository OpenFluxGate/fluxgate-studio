package org.fluxgate.studio.admin.monitoring;

import java.util.List;
import java.util.Set;
import org.bson.Document;

public record LiveTrafficResponse(long serverTime, long windowMillis, List<Window> windows) {
  static Window window(Document doc) {
    List<Key> keys =
        documents(doc, "keys").stream()
            .filter(d -> validKey(d.getString("k")))
            .map(
                d ->
                    new Key(
                        d.getString("k"),
                        kind(d),
                        label(d),
                        n(d, "allowed"),
                        n(d, "rejected"),
                        nullable(d, "minRemaining"),
                        nullable(d, "capacity")))
            .toList();
    Set<String> kept = keys.stream().map(Key::k).collect(java.util.stream.Collectors.toSet());
    List<Sample> samples =
        documents(doc, "samples").stream()
            .filter(d -> kept.contains(d.getString("k")))
            .limit(100)
            .map(
                d ->
                    new Sample(
                        n(d, "timestamp"),
                        d.getString("k"),
                        kind(d),
                        Boolean.TRUE.equals(d.getBoolean("allowed")),
                        nullable(d, "remainingTokens"),
                        nullable(d, "capacity")))
            .toList();
    List<Endpoint> endpoints =
        documents(doc, "endpoints").stream()
            .limit(20)
            .map(
                d ->
                    new Endpoint(
                        LivePrivacy.endpoint(d.getString("path")),
                        LivePrivacy.method(d.getString("method")),
                        n(d, "allowed"),
                        n(d, "rejected")))
            .toList();
    Document others = doc.get("others", Document.class);
    long missingAllowed =
        documents(doc, "keys").stream()
            .filter(d -> !validKey(d.getString("k")))
            .mapToLong(d -> n(d, "allowed"))
            .sum();
    long missingRejected =
        documents(doc, "keys").stream()
            .filter(d -> !validKey(d.getString("k")))
            .mapToLong(d -> n(d, "rejected"))
            .sum();
    return new Window(
        doc.getString("source"),
        doc.getString("instance"),
        doc.getString("ruleSetId"),
        n(doc, "windowStart"),
        5000,
        n(doc, "allowed"),
        n(doc, "rejected"),
        keys,
        new Counts(n(others, "allowed") + missingAllowed, n(others, "rejected") + missingRejected),
        endpoints,
        samples);
  }

  private static boolean validKey(String key) {
    return key != null && key.matches("(ip|user|key|global|unknown)#[0-9a-f]{24}");
  }

  private static String kind(Document doc) {
    String value = LivePrivacy.text(doc, "kind");
    return Set.of("ip", "user", "key", "global", "unknown").contains(value) ? value : "unknown";
  }

  private static String label(Document doc) {
    String value = LivePrivacy.text(doc, "label");
    if (value.equals("global")
        || value.equals("unknown")
        || value.equals("ip:masked")
        || value.matches("(?:[0-9]{1,3}\\.){3}x")
        || value.matches("(?:user|key):[^\\s]{0,2}\\*{4}[^\\s]{0,2}")) return value;
    return kind(doc) + ":masked";
  }

  private static List<Document> documents(Document doc, String field) {
    return doc.getList(field, Document.class, List.of());
  }

  private static long n(Document doc, String field) {
    return doc == null ? 0 : LiveWindowBuilder.number(doc, field);
  }

  private static Long nullable(Document doc, String field) {
    return doc.get(field) instanceof Number n ? n.longValue() : null;
  }

  public record Window(
      String source,
      String instance,
      String ruleSetId,
      long windowStart,
      long windowMillis,
      long allowed,
      long rejected,
      List<Key> keys,
      Counts others,
      List<Endpoint> endpoints,
      List<Sample> samples) {}

  public record Key(
      String k,
      String kind,
      String label,
      long allowed,
      long rejected,
      Long minRemaining,
      Long capacity) {}

  public record Counts(long allowed, long rejected) {}

  public record Endpoint(String path, String method, long allowed, long rejected) {}

  public record Sample(
      long timestamp,
      String k,
      String kind,
      boolean allowed,
      Long remainingTokens,
      Long capacity) {}
}
