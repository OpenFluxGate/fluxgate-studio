package org.fluxgate.studio.admin.controller;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assertj.core.api.SoftAssertions;
import org.fluxgate.studio.admin.audit.*;
import org.fluxgate.studio.admin.config.SecurityConfig;
import org.fluxgate.studio.admin.config.SettingsConfig;
import org.fluxgate.studio.admin.dto.response.PageResponse;
import org.fluxgate.studio.admin.dto.response.RuleResponse;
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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(AuditController.class)
@Import({
  SecurityConfig.class,
  SettingsConfig.class,
  AuditService.class,
  AuditHeaderPrivacyTest.Config.class
})
@TestPropertySource(
    properties = {
      "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:18080/realms/fluxgate",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:18080/realms/fluxgate/protocol/openid-connect/certs"
    })
class AuditHeaderPrivacyTest {
  static final String IP = "2001:db8:abcd:1234::42";
  static final String HOP = "203.0.113.42";
  static final String CLIENT = "verifier-client-user-493";
  static final String KEY = "verifier-api-credential-951";
  static final AuditActor OPERATOR = new AuditActor(CLIENT, IP, KEY);

  @TestConfiguration
  static class Config {
    @Bean
    Clock clock() {
      return Clock.systemUTC();
    }
  }

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @MockBean MongoAuditStore store;
  @MockBean MenuPolicyService policies;

  @BeforeEach
  void defaults() {
    when(policies.menus(true)).thenReturn(MenuPolicy.DEFAULT.admin());
    when(policies.menus(false)).thenReturn(MenuPolicy.DEFAULT.user());
  }

  @Test
  void verifierRuleSnapshotHeadersAreMaskedOnDetailAndSearch() throws Exception {
    var headers = Map.of("X-Forwarded-For", IP, "X-User-Id", CLIENT, "X-Api-Key", KEY);
    var raw = entry("headers", headers);
    var responses = readBoth(raw);
    SoftAssertions.assertSoftly(
        soft -> {
          for (int i = 0; i < responses.size(); i++) {
            var response = responses.get(i);
            soft.assertThat(response.get("before").toString())
                .as(i == 0 ? "detail" : "search")
                .doesNotContain(IP, CLIENT, KEY);
            soft.assertThat(response.at("/before/attributes/headers"))
                .isEqualTo(
                    json.valueToTree(
                        Map.of(
                            "X-Forwarded-For",
                            "ip:masked",
                            "X-User-Id",
                            "user:masked",
                            "X-Api-Key",
                            "key:masked")));
          }
        });
    assertThat(raw.before().toString()).contains(IP, CLIENT, KEY);
  }

  @ParameterizedTest
  @ValueSource(strings = {"headers", "REQUEST_HEADERS", "response-headers", "customHeaders"})
  void headerFamiliesAndUnknownValuesFailClosedWithoutChangingActorsOrStoredEvidence(
      String container) throws Exception {
    var headers = new LinkedHashMap<String, Object>();
    var expected = new LinkedHashMap<String, Object>();
    for (String name :
        List.of(
            "X-Forwarded-For",
            "X-Real-IP",
            "Forwarded",
            "True-Client-IP",
            "CF-Connecting-IP",
            "Vendor-Origin-IP",
            "X-IP-Address",
            "Vendor-Client-Address",
            "X-Remote-Address")) {
      headers.put(name, "for=\"[" + IP + "]\";by=" + HOP + ", " + HOP);
      expected.put(name, "ip:masked");
    }
    for (String name :
        List.of(
            "X-User-Id",
            "X-Client-Id",
            "X-Remote-User",
            "X-Subject-Id",
            "X-Account-Id",
            "X-Identity",
            "X-Principal",
            "X-Session-Id")) {
      headers.put(name, CLIENT);
      expected.put(name, "user:masked");
    }
    for (String name :
        List.of(
            "X-Api-Key",
            "Authorization",
            "Proxy-Authorization",
            "X-User-Token",
            "X-Client-Secret",
            "Cookie",
            "X-Credential")) {
      headers.put(name, KEY);
      expected.put(name, "key:masked");
    }
    headers.put("x_fOrWaRdEd_fOr", List.of(IP, HOP));
    expected.put("x_fOrWaRdEd_fOr", List.of("ip:masked", "ip:masked"));
    headers.put("X-User-Identity", Map.of("nested", List.of(CLIENT, IP)));
    expected.put("X-User-Identity", Map.of("nested", List.of("user:masked", "user:masked")));
    headers.put("X-Acme-Opaque", List.of(CLIENT, KEY, IP));
    expected.put("X-Acme-Opaque", List.of("unknown", "unknown", "unknown"));
    headers.put("Content-Type", "application/json");
    expected.put("Content-Type", "unknown");
    headers.put("X-Missing", null);
    expected.put("X-Missing", null);
    var raw = entry(container, headers);
    var original = json.valueToTree(raw);
    for (var response : readBoth(raw)) {
      for (String payload : List.of("target", "before", "after", "detail")) {
        assertThat(response.at("/" + payload + "/attributes/" + container))
            .isEqualTo(json.valueToTree(expected));
        assertThat(response.get(payload).toString()).doesNotContain(IP, HOP, CLIENT, KEY);
        assertThat(response.at("/" + payload + "/name").asText()).isEqualTo("Ordinary rule");
        assertThat(response.at("/" + payload + "/attributes/k").asText())
            .isEqualTo("user#existing-fingerprint");
        assertThat(response.at("/" + payload + "/attributes/ordinary").asText())
            .isEqualTo("unchanged");
      }
    }
    JsonNode unchanged = json.valueToTree(raw);
    assertThat(unchanged).isEqualTo(original);
    assertThat(headers.get("x_fOrWaRdEd_fOr")).isEqualTo(List.of(IP, HOP));
    assertThat(AuditService.masked(AuditService.masked(raw))).isEqualTo(AuditService.masked(raw));
  }

  private AuditEntry entry(String container, Map<String, ?> headers) {
    var snapshot =
        RuleDiff.snapshot(
            new RuleResponse(
                "configured-rule",
                "Ordinary rule",
                true,
                "PER_IP",
                "ip",
                "REJECT_REQUEST",
                List.of(),
                "configured-set",
                List.of(),
                Map.of(
                    container, headers, "ordinary", "unchanged", "k", "user#existing-fingerprint"),
                1));
    return new AuditEntry(
        "abc",
        Instant.EPOCH,
        OPERATOR,
        AuditAction.RULE_UPDATE,
        snapshot,
        snapshot,
        snapshot,
        snapshot);
  }

  private List<JsonNode> readBoth(AuditEntry raw) throws Exception {
    when(store.findById("abc")).thenReturn(Optional.of(raw));
    when(store.search(any())).thenReturn(new PageResponse<>(List.of(raw), 2, 3, 10));
    var admin = jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    var detail =
        json.readTree(
            mvc.perform(get("/api/audit/abc").with(admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    var search =
        json.readTree(
            mvc.perform(
                    get("/api/audit")
                        .with(admin)
                        .param("actor", IP)
                        .param("page", "2")
                        .param("size", "3"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    assertThat(search.get("totalElements").asInt()).isEqualTo(10);
    assertThat(search.get("page").asInt()).isEqualTo(2);
    assertThat(search.get("size").asInt()).isEqualTo(3);
    var responses = List.of(detail, search.at("/content/0"));
    for (var response : responses)
      assertThat(response.get("actor")).isEqualTo(json.valueToTree(OPERATOR));
    verify(store).search(new AuditQuery(null, IP, null, null, null, 2, 3));
    verify(store, never()).insert(any());
    return responses;
  }
}
