package org.fluxgate.studio.admin.monitoring;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bson.Document;
import org.fluxgate.studio.admin.dto.response.RuleResponse;

public class LivePrivacy {
  private final SecretKeySpec secret;

  public LivePrivacy(String secret) {
    if (secret == null || secret.length() < 32) {
      throw new IllegalArgumentException("Live fingerprint secret needs at least 32 characters");
    }
    this.secret = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
  }

  public Identity identify(Document event, RuleResponse rule) {
    String kind =
        rule == null || rule.scope() == null
            ? "unknown"
            : switch (rule.scope()) {
              case "PER_IP" -> "ip";
              case "PER_USER" -> "user";
              case "PER_API_KEY" -> "key";
              case "GLOBAL" -> "global";
              default -> "unknown";
            };
    String field =
        switch (kind) {
          case "ip" -> "clientIp";
          case "user" -> "userId";
          case "key" -> "apiKey";
          default -> "";
        };
    String raw = field.isEmpty() ? kind : text(event, field);
    if (raw.isBlank()) {
      kind = "unknown";
      raw = "unknown";
    }
    Long capacity =
        rule == null || rule.bands() == null
            ? null
            : rule.bands().stream()
                .map(b -> b.capacity())
                .filter(c -> c > 0)
                .min(Long::compare)
                .orElse(null);
    String ruleId = text(event, "ruleId");
    String ruleSetId = rule == null ? text(event, "ruleSetId") : normalizeRuleSet(rule.ruleSetId());
    if (ruleSetId.isBlank()) ruleSetId = "unassigned";
    return new Identity(fingerprint(ruleSetId, ruleId, kind, raw), kind, mask(kind, raw), capacity);
  }

  static String normalizeRuleSet(String ruleSetId) {
    return ruleSetId == null ? "default" : ruleSetId;
  }

  public String fingerprint(String ruleSetId, String ruleId, String kind, String raw) {
    return fingerprint("live", ruleSetId, ruleId, kind, raw);
  }

  public String rejectedFingerprint(String ruleSetId, String raw) {
    return fingerprint("rejected-ranking", ruleSetId, "", "user", raw);
  }

  private String fingerprint(
      String context, String ruleSetId, String ruleId, String kind, String raw) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(secret);
      byte[] digest =
          mac.doFinal(
              (context
                      + "\0"
                      + normalizeRuleSet(ruleSetId)
                      + "\0"
                      + ruleId
                      + "\0"
                      + kind
                      + "\0"
                      + raw)
                  .getBytes(StandardCharsets.UTF_8));
      return kind + "#" + HexFormat.of().formatHex(digest).substring(0, 24);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Live fingerprint algorithm unavailable", e);
    }
  }

  static String mask(String kind, String raw) {
    return switch (kind) {
      case "ip" ->
          raw.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")
              ? raw.substring(0, raw.lastIndexOf('.') + 1) + "x"
              : "ip:masked";
      case "user", "key" -> kind + ":" + KeyMasker.mask(raw);
      case "global" -> "global";
      default -> "unknown";
    };
  }

  public static String endpoint(String raw) {
    String path = raw == null ? "" : raw.split("[?#]", 2)[0];
    StringBuilder result = new StringBuilder();
    int count = 0;
    for (String segment : path.split("/")) {
      if (segment.isBlank()) continue;
      if (++count > 6) {
        result.append("/{segment}");
        break;
      }
      result
          .append('/')
          .append(segment.equals("api") || segment.matches("v[0-9]{1,2}") ? segment : "{segment}");
    }
    return result.isEmpty() ? "/" : result.toString();
  }

  public static String method(String raw) {
    return raw != null
            && Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")
                .contains(raw.toUpperCase(Locale.ROOT))
        ? raw.toUpperCase(Locale.ROOT)
        : "OTHER";
  }

  static String text(Document document, String field) {
    Object value = document.get(field);
    return value instanceof String string ? string : "";
  }

  public record Identity(String k, String kind, String label, Long capacity) {}
}
