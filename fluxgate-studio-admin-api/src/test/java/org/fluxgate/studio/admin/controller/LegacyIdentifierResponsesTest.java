package org.fluxgate.studio.admin.controller;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fluxgate.studio.admin.audit.*;
import org.fluxgate.studio.admin.config.SecurityConfig;
import org.fluxgate.studio.admin.config.SettingsConfig;
import org.fluxgate.studio.admin.monitoring.*;
import org.fluxgate.studio.admin.settings.MenuPolicy;
import org.fluxgate.studio.admin.settings.MenuPolicyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(
    controllers = {MonitoringController.class, KeyLookupController.class, AuditController.class})
@Import({
  SecurityConfig.class,
  SettingsConfig.class,
  KeyLookupService.class,
  LegacyIdentifierResponsesTest.Config.class
})
@TestPropertySource(
    properties = {
      "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:18080/realms/fluxgate",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:18080/realms/fluxgate/protocol/openid-connect/certs"
    })
class LegacyIdentifierResponsesTest {
  static final long NOW = 1794600000000L;
  static final String SECRET = "test-only-legacy-fingerprint-secret-32-characters";
  static final String CLIENT = "fixture-client-identifier";
  static final AuditActor ACTOR =
      new AuditActor("operator-subject", "operator-name", "Operator Name");
  static final AuditEntry ENTRY =
      new AuditEntry(
          "abc",
          Instant.ofEpochMilli(NOW),
          ACTOR,
          AuditAction.KEY_LOOKUP,
          Map.of("ruleId", "configured-rule"),
          Map.of("attributes", Map.of("userId", CLIENT)),
          Map.of("clientIp", "203.0.113.42"),
          Map.of(
              "value",
              CLIENT,
              "transform",
              "none",
              "window",
              "24h",
              "events",
              List.of(
                  Map.of(
                      "apiKey",
                      "fixture-api-credential",
                      "endpoint",
                      "/api/users/fixture-client-identifier?apiKey=fixture-api-credential"))));

  @TestConfiguration
  static class Config {
    @Bean
    Clock clock() {
      return Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
    }

    @Bean
    LiveRollupProperties live() {
      return new LiveRollupProperties(true, SECRET);
    }

    @Bean
    MonitoringProperties monitoring() {
      return new MonitoringProperties(
          "", "events", true, Duration.ZERO, Duration.ofSeconds(5), List.of("none", "sha256"));
    }
  }

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @MockBean MonitoringService monitoring;
  @MockBean MongoEventStore events;
  @MockBean AuditService audit;
  @MockBean MenuPolicyService policies;

  @BeforeEach
  void defaults() {
    when(policies.menus(true)).thenReturn(MenuPolicy.DEFAULT.admin());
    when(policies.menus(false)).thenReturn(MenuPolicy.DEFAULT.user());
    when(events.recentDecisions(anyString(), anyLong(), anyLong(), anyInt())).thenReturn(List.of());
    when(events.buckets(anyLong(), anyLong(), anyLong(), isNull(), anyString()))
        .thenReturn(List.of());
  }

  @ParameterizedTest
  @ValueSource(strings = {"USER", "ADMIN"})
  void rankingNeverReturnsRawKeysAndKeepsTheExistingPrivateFingerprints(String role)
      throws Exception {
    when(monitoring.topRejected(any(), isNull(), eq(20), anyBoolean()))
        .thenReturn(
            List.of(
                new RejectedKeyResponse("a", CLIENT, false, 3, NOW - 1),
                new RejectedKeyResponse("a", "203.0.113.42", false, 2, NOW - 2),
                new RejectedKeyResponse("b", CLIENT, false, 1, NOW - 3)));
    String body =
        mvc.perform(
                get("/api/monitoring/top-rejected")
                    .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_" + role))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].key").value("user:masked"))
            .andExpect(jsonPath("$[0].masked").value(true))
            .andExpect(jsonPath("$[0].rejected").value(3))
            .andExpect(jsonPath("$[0].lastRejectedAt").value(NOW - 1))
            .andReturn()
            .getResponse()
            .getContentAsString();
    var rows = json.readTree(body);
    var privacy = new LivePrivacy(SECRET);
    assertThat(rows.get(0).get("k").asText()).isEqualTo(privacy.rejectedFingerprint("a", CLIENT));
    assertThat(rows.get(1).get("k").asText())
        .isEqualTo(privacy.rejectedFingerprint("a", "203.0.113.42"));
    assertThat(rows.get(2).get("k").asText()).isEqualTo(privacy.rejectedFingerprint("b", CLIENT));
    assertThat(rows.get(0).get("k"))
        .isNotEqualTo(rows.get(1).get("k"))
        .isNotEqualTo(rows.get(2).get("k"));
    assertThat(body).doesNotContain(CLIENT, "203.0.113.42");
  }

  @ParameterizedTest
  @ValueSource(strings = {"none", "sha256"})
  void lookupAcceptsTheOriginalInputButDoesNotEchoItOrOtherEndpointIdentifiers(String transform)
      throws Exception {
    String matched = KeyTransform.parse(transform, List.of("none", "sha256")).apply(CLIENT);
    when(events.recentDecisions(eq(matched), anyLong(), anyLong(), eq(100)))
        .thenReturn(
            List.of(
                new KeyDecision(
                    NOW - 1,
                    "a",
                    "configured-rule",
                    "/api/users/203.0.113.42/fixture-client-identifier?apiKey=fixture-api-credential#fragment",
                    "POST",
                    false,
                    2,
                    1000),
                new KeyDecision(
                    NOW - 2, "a", "configured-rule", null, "fixture-api-credential", true, 3, 0)));
    String body =
        mvc.perform(
                post("/api/keys/decisions")
                    .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        json.writeValueAsString(
                            Map.of("value", CLIENT, "transform", transform, "window", "24h"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.key").value("user:masked"))
            .andExpect(jsonPath("$.transform").value(transform))
            .andExpect(jsonPath("$.recent[0].endpoint").value("/api/{segment}/{segment}/{segment}"))
            .andExpect(jsonPath("$.recent[0].method").value("POST"))
            .andExpect(jsonPath("$.recent[0].remainingTokens").value(2))
            .andExpect(jsonPath("$.recent[1].endpoint").value("/"))
            .andExpect(jsonPath("$.recent[1].method").value("OTHER"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(body)
        .doesNotContain(CLIENT, matched, "203.0.113.42", "fixture-api-credential", "fragment");
    verify(events).lastDecisionByRuleSet(eq(matched), anyLong(), anyLong());
    verify(audit).recordKeyLookup(any(), eq(CLIENT), eq(transform), eq("24h"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void auditMasksClientPayloadsWithOrWithoutKeysMenuAndPreservesTheOperator(boolean keys)
      throws Exception {
    when(policies.menus(true))
        .thenReturn(keys ? MenuPolicy.DEFAULT.admin() : List.of("audit", "settings"));
    when(audit.find("abc")).thenReturn(Optional.of(ENTRY));
    String body =
        mvc.perform(
                get("/api/audit/abc")
                    .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.detail.value").value("user:masked"))
            .andExpect(jsonPath("$.before.attributes.userId").value("user:masked"))
            .andExpect(jsonPath("$.after.clientIp").value("ip:masked"))
            .andExpect(jsonPath("$.detail.events[0].apiKey").value("key:masked"))
            .andExpect(jsonPath("$.detail.events[0].endpoint").value("/api/{segment}/{segment}"))
            .andExpect(jsonPath("$.actor.subject").value(ACTOR.subject()))
            .andExpect(jsonPath("$.actor.username").value(ACTOR.username()))
            .andExpect(jsonPath("$.actor.name").value(ACTOR.name()))
            .andExpect(jsonPath("$.target.ruleId").value("configured-rule"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(body).doesNotContain(CLIENT, "203.0.113.42", "fixture-api-credential");
  }

  @Test
  void authenticationAndAdminRestrictionsStillApplyToAllThreePaths() throws Exception {
    mvc.perform(get("/api/monitoring/top-rejected")).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/audit/abc")).andExpect(status().isUnauthorized());
    mvc.perform(post("/api/keys/decisions").contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isUnauthorized());
    mvc.perform(
            get("/api/audit/abc").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))))
        .andExpect(status().isForbidden());
    mvc.perform(
            post("/api/keys/decisions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))))
        .andExpect(status().isForbidden());
    verifyNoInteractions(monitoring, events, audit);
  }
}
