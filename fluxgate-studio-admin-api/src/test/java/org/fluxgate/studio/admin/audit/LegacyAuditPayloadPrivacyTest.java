package org.fluxgate.studio.admin.audit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fluxgate.studio.admin.dto.response.PageResponse;
import org.junit.jupiter.api.Test;

class LegacyAuditPayloadPrivacyTest {
  static final AuditActor OPERATOR =
      new AuditActor("operator-subject", "operator-name", "Operator Name");

  static AuditEntry entry(AuditAction action) {
    var detail = new LinkedHashMap<String, Object>();
    detail.put("value", "fixture-client-identifier");
    detail.put("window", "24h");
    detail.put("missing", null);
    detail.put(
        "events",
        new ArrayList<>(
            List.of(
                Map.of(
                    "USER_ID",
                    "fixture-client-identifier",
                    "client-ip",
                    "203.0.113.42",
                    "API_KEY",
                    "fixture-api-credential"))));
    detail.put("endpoint", "/api/users/fixture-client-identifier?key=fixture-api-credential");
    detail.put("method", "POST");
    return new AuditEntry(
        "abc",
        Instant.EPOCH,
        OPERATOR,
        action,
        Map.of("ruleId", "configured-rule"),
        Map.of("userId", "fixture-client-identifier"),
        Map.of("apiKey", "fixture-api-credential", "count", 7),
        detail);
  }

  @Test
  void bothReadPathsMaskHistoricalPayloadsWithoutMutatingStoredEvidenceOrOperatorAttribution() {
    var store = mock(MongoAuditStore.class);
    var service = new AuditService(store, Clock.systemUTC());
    var raw = entry(AuditAction.KEY_LOOKUP);
    when(store.findById("abc")).thenReturn(Optional.of(raw));
    when(store.search(any())).thenReturn(new PageResponse<>(List.of(raw), 0, 50, 1));
    for (var result :
        List.of(
            service.find("abc").orElseThrow(),
            service
                .search(new AuditQuery(null, "operator-name", null, null, null, 0, 50))
                .content()
                .getFirst())) {
      assertThat(result.actor()).isSameAs(OPERATOR);
      assertThat(result.detail())
          .containsEntry("value", "user:masked")
          .containsEntry("missing", null)
          .containsEntry("window", "24h")
          .containsEntry("endpoint", "/api/{segment}/{segment}");
      assertThat(result.detail().get("events"))
          .isEqualTo(
              List.of(
                  Map.of(
                      "USER_ID",
                      "user:masked",
                      "client-ip",
                      "ip:masked",
                      "API_KEY",
                      "key:masked")));
      assertThat(result.before()).containsEntry("userId", "user:masked");
      assertThat(result.after()).containsEntry("apiKey", "key:masked").containsEntry("count", 7);
      assertThat(result.target()).containsEntry("ruleId", "configured-rule");
      assertThat(AuditService.masked(result)).isEqualTo(result);
    }
    assertThat(raw.detail()).containsEntry("value", "fixture-client-identifier");
    assertThat(raw.before()).containsEntry("userId", "fixture-client-identifier");
    verify(store).search(new AuditQuery(null, "operator-name", null, null, null, 0, 50));
    when(store.findById("missing")).thenReturn(Optional.empty());
    assertThat(service.find("missing")).isEmpty();
  }

  @Test
  void clientFieldsInNonLookupAuditPayloadsAreMaskedWithoutChangingUnrelatedValues() {
    var raw = entry(AuditAction.RULE_UPDATE);
    raw.detail().put("value", "ordinary-setting");
    var masked = AuditService.masked(raw);
    assertThat(masked.actor()).isSameAs(OPERATOR);
    assertThat(masked.detail()).containsEntry("value", "ordinary-setting");
    assertThat(masked.before()).containsEntry("userId", "user:masked");
    assertThat(masked.after()).containsEntry("apiKey", "key:masked");
  }

  @Test
  void nestedSensitiveFieldsUseKindLabelsAndExistingFingerprintsRemainAvailable() {
    var detail = new LinkedHashMap<String, Object>();
    for (String field : List.of("apiKey", "key", "Authorization", "X-API-Key")) {
      detail.put(field, "fixture-api-credential");
    }
    detail.put("IP", "203.0.113.42");
    detail.put("client_ip", "203.0.113.42");
    detail.put("user-id", "fixture-client-identifier");
    detail.put("k", "user#existing-fingerprint");
    detail.put("decisions", List.of(Map.of("path", "/api/v1/users/fixture-client-identifier")));
    var raw =
        new AuditEntry(
            "abc", Instant.EPOCH, OPERATOR, AuditAction.RULE_UPDATE, detail, null, null, null);
    var masked = AuditService.masked(raw);
    for (String field : List.of("apiKey", "key", "Authorization", "X-API-Key")) {
      assertThat(masked.target()).containsEntry(field, "key:masked");
    }
    assertThat(masked.target())
        .containsEntry("IP", "ip:masked")
        .containsEntry("client_ip", "ip:masked")
        .containsEntry("user-id", "user:masked")
        .containsEntry("k", "user#existing-fingerprint")
        .containsEntry("decisions", List.of(Map.of("path", "/api/v1/{segment}/{segment}")));
  }

  @Test
  void nullPayloadsAndNullIdentifiersRemainNullAndMalformedEndpointsFailClosed() {
    var detail = new LinkedHashMap<String, Object>();
    detail.put("userId", null);
    detail.put("endpoint", Map.of("nested", "fixture-api-credential"));
    detail.put("method", List.of("fixture-api-credential"));
    var raw =
        new AuditEntry(
            "abc", Instant.EPOCH, OPERATOR, AuditAction.KEY_LOOKUP, null, null, null, detail);
    var masked = AuditService.masked(raw);
    assertThat(masked.target()).isNull();
    assertThat(masked.before()).isNull();
    assertThat(masked.after()).isNull();
    assertThat(masked.detail())
        .containsEntry("userId", null)
        .containsEntry("endpoint", "/")
        .containsEntry("method", "OTHER");
  }
}
