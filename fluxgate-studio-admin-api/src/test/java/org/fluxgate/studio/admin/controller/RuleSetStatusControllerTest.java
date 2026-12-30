package org.fluxgate.studio.admin.controller;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.fluxgate.studio.admin.config.SecurityConfig;
import org.fluxgate.studio.admin.config.SettingsConfig;
import org.fluxgate.studio.admin.exception.PolicyApiException;
import org.fluxgate.studio.admin.exception.StorageOperationException;
import org.fluxgate.studio.admin.service.PolicyPublicationService;
import org.fluxgate.studio.admin.service.RuleService;
import org.fluxgate.studio.admin.settings.MenuPolicyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** Who may ask for the status of a rule set, and what a failure looks like. */
@WebMvcTest(controllers = RuleSetStatusController.class)
@Import({SecurityConfig.class, SettingsConfig.class})
@TestPropertySource(
    properties = {
      "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:18080/realms/fluxgate",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:18080/certs"
    })
class RuleSetStatusControllerTest {

  private static final String PATH = "/api/rule-set-status";

  @Autowired private MockMvc mvc;
  @MockBean private RuleService ruleService;
  @MockBean private PolicyPublicationService policies;
  @MockBean private MenuPolicyService menus;

  @BeforeEach
  void setUp() {
    when(menus.menus(false)).thenReturn(List.of("overview", "rules"));
  }

  @Test
  @WithMockUser(roles = "USER")
  void aViewerGetsTheTwoFactsAndNothingElse() throws Exception {
    when(policies.isPublished("team a/b")).thenReturn(true);
    when(ruleService.countDeniedKeys("team a/b")).thenReturn(3);

    mvc.perform(get(PATH).param("ruleSetId", "team a/b"))
        .andExpect(status().isOk())
        .andExpect(content().json("{\"published\":true,\"deniedKeys\":3}", true));
  }

  @Test
  void aCallerWithoutATokenIsRefused() throws Exception {
    mvc.perform(get(PATH).param("ruleSetId", "set")).andExpect(status().isUnauthorized());
    verifyNoInteractions(ruleService, policies);
  }

  @Test
  @WithMockUser(roles = "USER")
  void theStatusBelongsToTheRulesMenu() throws Exception {
    when(menus.menus(false)).thenReturn(List.of("overview"));

    mvc.perform(get(PATH).param("ruleSetId", "set")).andExpect(status().isForbidden());
    verifyNoInteractions(ruleService, policies);
  }

  @Test
  @WithMockUser(roles = "USER")
  void theRuleSetHasToBeNamed() throws Exception {
    mvc.perform(get(PATH)).andExpect(status().isBadRequest());
    mvc.perform(get(PATH).param("ruleSetId", " ")).andExpect(status().isBadRequest());
    verifyNoInteractions(ruleService, policies);
  }

  @Test
  @WithMockUser(roles = "USER")
  void aFailureOfTheStorageIsNoAnswerThatNothingIsThere() throws Exception {
    when(policies.isPublished("set"))
        .thenThrow(
            new PolicyApiException(HttpStatus.SERVICE_UNAVAILABLE, "Policy storage unavailable"));
    mvc.perform(get(PATH).param("ruleSetId", "set"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.message").value("Policy storage unavailable"));

    when(ruleService.countDeniedKeys("other"))
        .thenThrow(new StorageOperationException("findAccessControl", "private detail"));
    mvc.perform(get(PATH).param("ruleSetId", "other"))
        .andExpect(status().isInternalServerError())
        .andExpect(
            jsonPath("$.message").value("Storage operation failed. Please try again later."));
  }
}
