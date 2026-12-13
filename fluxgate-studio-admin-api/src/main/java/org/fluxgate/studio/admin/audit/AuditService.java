package org.fluxgate.studio.admin.audit;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.fluxgate.studio.admin.dto.response.PageResponse;
import org.fluxgate.studio.admin.exception.StorageConnectionException;
import org.fluxgate.studio.admin.monitoring.LivePrivacy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

/** Applies the audit policy. A change is kept even when its record fails, a lookup is not. */
@Service
public class AuditService {

  public static final String HEADER = "X-Studio-Audit";
  public static final String FAILED = "failed";

  private static final Logger log = LoggerFactory.getLogger(AuditService.class);

  private final MongoAuditStore store;
  private final Clock clock;

  public AuditService(MongoAuditStore store, Clock clock) {
    this.store = store;
    this.clock = clock;
  }

  public boolean recordChange(
      Authentication authentication,
      AuditAction action,
      Map<String, Object> target,
      Map<String, Object> before,
      Map<String, Object> after,
      Map<String, Object> detail) {
    try {
      store.insert(
          new AuditEntry(
              null,
              clock.instant(),
              AuditActor.from(authentication),
              action,
              target,
              before,
              after,
              detail));
      return true;
    } catch (RuntimeException e) {
      log.error("Audit record for {} on {} was not stored", action, target, e);
      return false;
    }
  }

  public void recordKeyLookup(
      Authentication authentication, String value, String transform, String window) {
    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("value", value);
    detail.put("transform", transform);
    detail.put("window", window);
    try {
      store.insert(
          new AuditEntry(
              null,
              clock.instant(),
              AuditActor.from(authentication),
              AuditAction.KEY_LOOKUP,
              null,
              null,
              null,
              detail));
    } catch (RuntimeException e) {
      throw new StorageConnectionException("Audit log", "key lookup was not recorded", e);
    }
  }

  public PageResponse<AuditEntry> search(AuditQuery query) {
    PageResponse<AuditEntry> page = store.search(query);
    return new PageResponse<>(
        page.content().stream().map(AuditService::masked).toList(),
        page.page(),
        page.size(),
        page.totalElements());
  }

  public Optional<AuditEntry> find(String id) {
    return store.findById(id).map(AuditService::masked);
  }

  public static AuditEntry masked(AuditEntry entry) {
    return new AuditEntry(
        entry.id(),
        entry.at(),
        entry.actor(),
        entry.action(),
        maskedPayload(entry.target(), false),
        maskedPayload(entry.before(), false),
        maskedPayload(entry.after(), false),
        maskedPayload(entry.detail(), entry.action() == AuditAction.KEY_LOOKUP));
  }

  private static Map<String, Object> maskedPayload(Map<String, Object> payload, boolean lookup) {
    if (payload == null) return null;
    Map<String, Object> result = new LinkedHashMap<>();
    payload.forEach((field, value) -> result.put(field, maskedValue(field, value, lookup)));
    return result;
  }

  private static Object maskedValue(String field, Object value, boolean lookup) {
    if (value == null) return null;
    String name = field.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT);
    if (name.equals("header") || name.endsWith("headers")) return maskedHeaders(value);
    if (lookup && name.equals("value")) return "user:masked";
    switch (name) {
      case "clientip", "ip" -> {
        return "ip:masked";
      }
      case "userid" -> {
        return "user:masked";
      }
      case "apikey", "key", "authorization", "xapikey" -> {
        return "key:masked";
      }
      case "endpoint", "path" -> {
        return LivePrivacy.endpoint(value instanceof String path ? path : null);
      }
      case "method" -> {
        return LivePrivacy.method(value instanceof String method ? method : null);
      }
      default -> {}
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> result = new LinkedHashMap<>();
      map.forEach(
          (key, nested) -> {
            if (key instanceof String nameKey)
              result.put(nameKey, maskedValue(nameKey, nested, lookup));
          });
      return result;
    }
    if (value instanceof List<?> list)
      return list.stream().map(item -> maskedValue("", item, lookup)).toList();
    return value;
  }

  private static Object maskedHeaders(Object value) {
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> result = new LinkedHashMap<>();
      map.forEach(
          (key, nested) -> {
            if (key instanceof String name)
              result.put(name, maskedHeaderValue(nested, headerLabel(name)));
          });
      return result;
    }
    if (value instanceof List<?> list)
      return list.stream().map(AuditService::maskedHeaders).toList();
    return maskedHeaderValue(value, "unknown");
  }

  private static String headerLabel(String field) {
    String name = field.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT);
    if (name.contains("key")
        || name.contains("auth")
        || name.contains("token")
        || name.contains("secret")
        || name.contains("credential")
        || name.contains("cookie")) return "key:masked";
    if (name.contains("forwarded")
        || name.endsWith("ip")
        || name.contains("ipaddress")
        || name.contains("remoteaddr")
        || name.contains("clientaddress")) return "ip:masked";
    if (name.contains("user")
        || name.contains("client")
        || name.contains("subject")
        || name.contains("identity")
        || name.contains("principal")
        || name.contains("account")
        || name.contains("session")) return "user:masked";
    return "unknown";
  }

  private static Object maskedHeaderValue(Object value, String label) {
    if (value == null) return null;
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> result = new LinkedHashMap<>();
      map.forEach(
          (key, nested) -> {
            if (key instanceof String name) result.put(name, maskedHeaderValue(nested, label));
          });
      return result;
    }
    if (value instanceof List<?> list)
      return list.stream().map(item -> maskedHeaderValue(item, label)).toList();
    return label;
  }

  public static <B extends ResponseEntity.HeadersBuilder<B>> B flag(B builder, boolean audited) {
    return audited ? builder : builder.header(HEADER, FAILED);
  }
}
