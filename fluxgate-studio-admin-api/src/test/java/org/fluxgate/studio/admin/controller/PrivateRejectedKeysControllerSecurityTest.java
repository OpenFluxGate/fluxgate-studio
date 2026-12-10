package org.fluxgate.studio.admin.controller;

import static org.assertj.core.api.Assertions.*;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.fluxgate.studio.admin.config.SecurityConfig;
import org.fluxgate.studio.admin.config.SettingsConfig;
import org.fluxgate.studio.admin.monitoring.LiveRollupProperties;
import org.fluxgate.studio.admin.monitoring.MonitoringService;
import org.fluxgate.studio.admin.monitoring.RejectedKeyResponse;
import org.fluxgate.studio.admin.settings.MenuPolicy;
import org.fluxgate.studio.admin.settings.MenuPolicyService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = PrivateRejectedKeysController.class)
@Import({
  SecurityConfig.class,
  SettingsConfig.class,
  PrivateRejectedKeysControllerSecurityTest.Config.class
})
@TestPropertySource(
    properties = {
      "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:18080/realms/fluxgate",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:18080/realms/fluxgate/protocol/openid-connect/certs",
      "app.security.cors.allowed-origins=http://localhost:3000"
    })
class PrivateRejectedKeysControllerSecurityTest {
  @Autowired MockMvc mvc;
  @Autowired Clock clock;
  @MockBean MonitoringService service;
  @MockBean MenuPolicyService policies;

  @TestConfiguration
  static class Config {
    @Bean
    Clock clock() {
      return Clock.fixed(Instant.ofEpochMilli(100000), ZoneOffset.UTC);
    }

    @Bean
    LiveRollupProperties live() {
      return new LiveRollupProperties(true, "local-private-rejected-test-secret-value");
    }
  }

  @BeforeEach
  void defaults() {
    when(policies.menus(false)).thenReturn(MenuPolicy.DEFAULT.user());
    when(policies.menus(true)).thenReturn(MenuPolicy.DEFAULT.admin());
    when(service.topRejected(any(), isNull(), eq(20), eq(true)))
        .thenReturn(
            List.of(
                new RejectedKeyResponse("checkout", "private-user-value", false, 7, 90000),
                new RejectedKeyResponse("login", "203.0.113.42", false, 3, 91000)));
  }

  void assertPrivateResponse() throws Exception {
    String body =
        mvc.perform(get("/api/monitoring/top-rejected-private"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].key").value("pr****ue"))
            .andExpect(jsonPath("$[0].masked").value(true))
            .andExpect(jsonPath("$[0].k", matchesPattern("user#[a-f0-9]{24}")))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(body).doesNotContain("private-user-value", "203.0.113.42");
    String again =
        mvc.perform(get("/api/monitoring/top-rejected-private"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(again).isEqualTo(body);
  }

  @Test
  @WithMockUser(roles = "USER")
  void readerSeesOnlyMaskedStableKeys() throws Exception {
    assertPrivateResponse();
  }

  @Test
  @WithMockUser(roles = "ADMIN")
  void adminSeesTheSamePrivateContract() throws Exception {
    assertPrivateResponse();
  }

  @Test
  @WithMockUser(roles = "USER")
  void identicalPrivateKeysInDifferentSetsHaveDistinctRankingFingerprints() {
    when(service.topRejected(any(), isNull(), eq(20), eq(true)))
        .thenReturn(
            List.of(
                new RejectedKeyResponse("a", "same-private-user", false, 2, 90000),
                new RejectedKeyResponse("b", "same-private-user", false, 3, 91000),
                new RejectedKeyResponse(null, "same-private-user", false, 4, 92000),
                new RejectedKeyResponse("default", "same-private-user", false, 5, 93000)));
    var controller =
        new PrivateRejectedKeysController(
            service,
            clock,
            new LiveRollupProperties(true, "local-private-rejected-test-secret-value"));
    var rows = controller.rejected("1h", null, null, null, 20);
    assertThat(rows.get(0).k()).isNotEqualTo(rows.get(1).k());
    assertThat(rows.get(2).k()).isEqualTo(rows.get(3).k());
    assertThat(rows).allMatch(row -> row.masked() && !row.key().contains("same-private-user"));
    assertThat(controller.rejected("1h", null, null, null, 20)).isEqualTo(rows);
  }

  @Test
  void anonymousIsDenied() throws Exception {
    mvc.perform(get("/api/monitoring/top-rejected-private")).andExpect(status().isUnauthorized());
  }

  @Test
  @WithMockUser(roles = "OTHER")
  void unrelatedRoleIsDenied() throws Exception {
    mvc.perform(get("/api/monitoring/top-rejected-private")).andExpect(status().isForbidden());
    verifyNoInteractions(service);
  }

  @Test
  @WithMockUser(roles = "USER")
  void hiddenOverviewIsDenied() throws Exception {
    when(policies.menus(false)).thenReturn(List.of());
    mvc.perform(get("/api/monitoring/top-rejected-private")).andExpect(status().isForbidden());
    verifyNoInteractions(service);
  }

  @Test
  void disabledAggregationNeedsNoPublicSecretAndReturnsNoKeys() {
    var controller =
        new PrivateRejectedKeysController(service, clock, new LiveRollupProperties(false, ""));
    assertThat(controller.rejected("1h", null, null, null, 20)).isEmpty();
    verifyNoInteractions(service);
  }
}
