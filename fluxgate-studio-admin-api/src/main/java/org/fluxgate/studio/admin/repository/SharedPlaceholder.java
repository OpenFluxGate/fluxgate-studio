package org.fluxgate.studio.admin.repository;

import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.fluxgate.core.config.RateLimitRule;

/**
 * Reads rules in which several limits share the placeholder name default. Core writes that name for
 * every limit without one, but it refuses to load a rule in which two limits have the same name,
 * and a service then refuses every request of the rule set. Studio reads such limits without a
 * name, so that the rule can be shown, saved and deleted. Saving it again stores empty names, and
 * those load.
 */
public final class SharedPlaceholder {

  private static final String PLACEHOLDER = "default";

  private static final String ATTRIBUTE = "studioSharedPlaceholder";

  /**
   * Exists in memory only. The driver refuses to write it, and no stored attribute can equal it.
   */
  private static final Object MARK = new Object();

  private SharedPlaceholder() {}

  /** True when the rule was read from a stored form that services cannot load. */
  public static boolean marks(RateLimitRule rule) {
    return rule.getAttributes().get(ATTRIBUTE) == MARK;
  }

  /** Takes the mark off attributes that are about to be stored or sent to a client. */
  public static void removeFrom(Map<String, Object> attributes) {
    attributes.remove(ATTRIBUTE, MARK);
  }

  /** The stored rule in a form that core can load. Every other rule comes back unchanged. */
  static Document readable(Document stored) {
    List<Document> bands = stored.getList("bands", Document.class, List.of());
    if (bands.stream().filter(SharedPlaceholder::holdsPlaceholder).count() < 2) {
      return stored;
    }
    List<Document> unnamed =
        bands.stream()
            .map(band -> holdsPlaceholder(band) ? new Document(band).append("label", "") : band)
            .toList();
    Document attributes = new Document(stored.get("attributes", new Document()));
    return new Document(stored)
        .append("bands", unnamed)
        .append("attributes", attributes.append(ATTRIBUTE, MARK));
  }

  private static boolean holdsPlaceholder(Document band) {
    return PLACEHOLDER.equals(band.get("label"));
  }
}
