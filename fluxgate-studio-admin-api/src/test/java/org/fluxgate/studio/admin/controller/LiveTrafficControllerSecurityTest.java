package org.fluxgate.studio.admin.controller;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import org.fluxgate.studio.admin.config.SecurityConfig;
import org.fluxgate.studio.admin.config.SettingsConfig;
import org.fluxgate.studio.admin.monitoring.LiveTrafficResponse;
import org.fluxgate.studio.admin.monitoring.LiveTrafficService;
import org.fluxgate.studio.admin.settings.MenuPolicy;
import org.fluxgate.studio.admin.settings.MenuPolicyService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = LiveTrafficController.class)
@Import({SecurityConfig.class, SettingsConfig.class})
@TestPropertySource(
    properties = {
      "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:18080/realms/fluxgate",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:18080/realms/fluxgate/protocol/openid-connect/certs",
      "app.security.cors.allowed-origins=http://localhost:3000"
    })
class LiveTrafficControllerSecurityTest {
  @Autowired MockMvc mvc;
  @MockBean LiveTrafficService service;
  @MockBean MenuPolicyService policies;

  @BeforeEach
  void defaults() {
    when(policies.menus(false)).thenReturn(MenuPolicy.DEFAULT.user());
    when(policies.menus(true)).thenReturn(MenuPolicy.DEFAULT.admin());
    when(service.live()).thenReturn(new LiveTrafficResponse(1000, 5000, List.of()));
  }

  @Test
  void anonymousIsDenied() throws Exception {
    mvc.perform(get("/api/monitoring/live")).andExpect(status().isUnauthorized());
  }

  @Test
  @WithMockUser(roles = "USER")
  void readerHasAccess() throws Exception {
    mvc.perform(get("/api/monitoring/live"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.windowMillis").value(5000));
  }

  @Test
  @WithMockUser(roles = "ADMIN")
  void adminUsesTheSameMaskedContract() throws Exception {
    mvc.perform(get("/api/monitoring/live"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.windows").isEmpty());
  }

  @Test
  @WithMockUser(roles = "USER")
  void hiddenOverviewIsDenied() throws Exception {
    when(policies.menus(false)).thenReturn(List.of());
    mvc.perform(get("/api/monitoring/live")).andExpect(status().isForbidden());
    verify(service, never()).live();
  }

  @Test
  @WithMockUser(roles = "OTHER")
  void unrelatedRoleIsDenied() throws Exception {
    mvc.perform(get("/api/monitoring/live")).andExpect(status().isForbidden());
  }
}
