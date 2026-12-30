package org.fluxgate.studio.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fluxgate.control.aop.RuleChangeAspect;
import org.fluxgate.control.notify.RuleChangeNotifier;
import org.fluxgate.core.config.LimitScope;
import org.fluxgate.core.config.OnLimitExceedPolicy;
import org.fluxgate.core.config.QuotaPeriod;
import org.fluxgate.core.config.RateLimitAlgorithm;
import org.fluxgate.core.config.RateLimitBand;
import org.fluxgate.core.config.RateLimitRule;
import org.fluxgate.core.spi.RateLimitRuleRepository;
import org.fluxgate.studio.admin.audit.AuditService;
import org.fluxgate.studio.admin.controller.RuleController;
import org.fluxgate.studio.admin.dto.request.CreateRuleRequest;
import org.fluxgate.studio.admin.dto.request.ImportRulesRequest;
import org.fluxgate.studio.admin.dto.request.RateBandRequest;
import org.fluxgate.studio.admin.dto.request.SimulateRequest;
import org.fluxgate.studio.admin.dto.request.UpdateRuleRequest;
import org.fluxgate.studio.admin.dto.response.ImportResultResponse;
import org.fluxgate.studio.admin.dto.response.PageResponse;
import org.fluxgate.studio.admin.dto.response.RuleResponse;
import org.fluxgate.studio.admin.dto.response.SimulationResponse;
import org.fluxgate.studio.admin.exception.GlobalExceptionHandler;
import org.fluxgate.studio.admin.exception.InvalidRuleException;
import org.fluxgate.studio.admin.exception.RuleAlreadyExistsException;
import org.fluxgate.studio.admin.exception.RuleNotFoundException;
import org.fluxgate.studio.admin.exception.RuleVersionMismatchException;
import org.fluxgate.studio.admin.exception.StorageOperationException;
import org.fluxgate.studio.admin.repository.RuleVersions;
import org.fluxgate.studio.admin.repository.StudioRuleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith(MockitoExtension.class)
class RuleServiceTest {

  @Mock private RateLimitRuleRepository ruleRepository;
  @Mock private StudioRuleRepository studioRuleRepository;

  private RuleService ruleService;

  @BeforeEach
  void setUp() {
    org.mockito.Mockito.lenient()
        .when(studioRuleRepository.normalizeRuleSetId(any()))
        .thenAnswer(invocation -> invocation.getArgument(0));
    ruleService = new RuleService(ruleRepository, studioRuleRepository);
  }

  private RateLimitRule createTestRule(String id, String name, boolean enabled) {
    return createTestRule(id, name, enabled, 1L);
  }

  private RateLimitRule createTestRule(String id, String name, boolean enabled, Long version) {
    RateLimitRule.Builder builder =
        RateLimitRule.builder(id)
            .name(name)
            .enabled(enabled)
            .scope(LimitScope.PER_IP)
            .keyStrategyId("ip")
            .onLimitExceedPolicy(OnLimitExceedPolicy.REJECT_REQUEST)
            .ruleSetId("test-ruleset");
    if (version != null) {
      builder.attribute(RuleVersions.VERSION_ATTRIBUTE, version);
    }
    builder.addBand(
        RateLimitBand.builder(Duration.ofSeconds(60), 100).label("100-per-minute").build());
    return builder.build();
  }

  @Test
  void aStorageWithoutDenyListsDeniesNoKey() {
    assertThat(ruleService.countDeniedKeys("test-ruleset")).isZero();
  }

  private CreateRuleRequest createRequest(String id, List<RateBandRequest> bands) {
    return new CreateRuleRequest(
        id,
        "Rule " + id,
        true,
        "PER_IP",
        "ip",
        "REJECT_REQUEST",
        bands,
        "test-ruleset",
        null,
        null);
  }

  private UpdateRuleRequest updateRequest(Long version) {
    return new UpdateRuleRequest(
        "Updated Rule",
        false,
        "PER_USER",
        "userId",
        "REJECT_REQUEST",
        List.of(new RateBandRequest(120L, 50L, "50-per-2minutes")),
        "test-ruleset",
        null,
        null,
        version);
  }

  @Nested
  @DisplayName("getAllRules")
  class GetAllRulesTests {

    @Test
    @DisplayName("should return all rules")
    void shouldReturnAllRules() {
      // given
      List<RateLimitRule> rules =
          List.of(
              createTestRule("rule-1", "Rule 1", true), createTestRule("rule-2", "Rule 2", false));
      when(studioRuleRepository.findPage(null, 0, Integer.MAX_VALUE)).thenReturn(rules);

      // when
      List<RuleResponse> result = ruleService.getAllRules();

      // then
      assertThat(result).hasSize(2);
      assertThat(result.get(0).id()).isEqualTo("rule-1");
      assertThat(result.get(1).id()).isEqualTo("rule-2");
      verify(studioRuleRepository).findPage(null, 0, Integer.MAX_VALUE);
    }

    @Test
    @DisplayName("should return empty list when no rules exist")
    void shouldReturnEmptyListWhenNoRulesExist() {
      // given
      when(studioRuleRepository.findPage(null, 0, Integer.MAX_VALUE)).thenReturn(List.of());

      // when
      List<RuleResponse> result = ruleService.getAllRules();

      // then
      assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("should wrap storage failures")
    void shouldWrapStorageFailures() {
      // given
      when(studioRuleRepository.findPage(null, 0, Integer.MAX_VALUE))
          .thenThrow(new IllegalStateException("mongo down"));

      // when/then
      assertThatThrownBy(() -> ruleService.getAllRules())
          .isInstanceOf(StorageOperationException.class);
    }

    @Test
    @DisplayName("should expose the version and hide it from attributes")
    void shouldExposeVersionAndHideItFromAttributes() {
      // given
      when(studioRuleRepository.findPage(null, 0, Integer.MAX_VALUE))
          .thenReturn(List.of(createTestRule("rule-1", "Rule 1", true, 7L)));

      // when
      RuleResponse result = ruleService.getAllRules().get(0);

      // then
      assertThat(result.version()).isEqualTo(7L);
      assertThat(result.attributes()).doesNotContainKey(RuleVersions.VERSION_ATTRIBUTE);
    }
  }

  @Nested
  @DisplayName("getRulesPage")
  class GetRulesPageTests {

    @Test
    @DisplayName("should return the requested page")
    void shouldReturnRequestedPage() {
      // given
      when(studioRuleRepository.findPage(null, 20, 10))
          .thenReturn(List.of(createTestRule("rule-1", "Rule 1", true)));
      when(studioRuleRepository.count(null)).thenReturn(42L);

      // when
      PageResponse<RuleResponse> page = ruleService.getRulesPage(null, 2, 10);

      // then
      assertThat(page.content()).hasSize(1);
      assertThat(page.page()).isEqualTo(2);
      assertThat(page.size()).isEqualTo(10);
      assertThat(page.totalElements()).isEqualTo(42L);
    }

    @Test
    @DisplayName("should reject a negative page index")
    void shouldRejectNegativePage() {
      assertThatThrownBy(() -> ruleService.getRulesPage(null, -1, 10))
          .isInstanceOf(InvalidRuleException.class)
          .hasMessageContaining("page");
    }

    @Test
    @DisplayName("should reject a size above the maximum")
    void shouldRejectSizeAboveMaximum() {
      assertThatThrownBy(() -> ruleService.getRulesPage(null, 0, RuleService.MAX_PAGE_SIZE + 1))
          .isInstanceOf(InvalidRuleException.class)
          .hasMessageContaining("size");
    }

    @Test
    @DisplayName("should reject a size below one")
    void shouldRejectSizeBelowOne() {
      assertThatThrownBy(() -> ruleService.getRulesPage(null, 0, 0))
          .isInstanceOf(InvalidRuleException.class)
          .hasMessageContaining("size");
    }

    @Test
    @DisplayName("should wrap storage failures")
    void shouldWrapStorageFailures() {
      // given
      when(studioRuleRepository.findPage("set", 0, 50))
          .thenThrow(new IllegalStateException("mongo down"));

      // when/then
      assertThatThrownBy(() -> ruleService.getRulesPage("set", 0, 50))
          .isInstanceOf(StorageOperationException.class);
    }
  }

  @Nested
  @DisplayName("getRuleById")
  class GetRuleByIdTests {

    @Test
    @DisplayName("should return rule when found")
    void shouldReturnRuleWhenFound() {
      // given
      RateLimitRule rule = createTestRule("test-rule", "Test Rule", true);
      when(studioRuleRepository.findById("test-rule")).thenReturn(Optional.of(rule));

      // when
      RuleResponse result = ruleService.getRuleById("test-rule");

      // then
      assertThat(result.id()).isEqualTo("test-rule");
      assertThat(result.name()).isEqualTo("Test Rule");
      assertThat(result.enabled()).isTrue();
    }

    @Test
    @DisplayName("should throw RuleNotFoundException when not found")
    void shouldThrowWhenNotFound() {
      // given
      when(studioRuleRepository.findById("non-existent")).thenReturn(Optional.empty());

      // when/then
      assertThatThrownBy(() -> ruleService.getRuleById("non-existent"))
          .isInstanceOf(RuleNotFoundException.class)
          .hasMessageContaining("non-existent");
    }

    @Test
    @DisplayName("should wrap storage failures")
    void shouldWrapStorageFailures() {
      // given
      when(studioRuleRepository.findById("test-rule"))
          .thenThrow(new IllegalStateException("mongo down"));

      // when/then
      assertThatThrownBy(() -> ruleService.getRuleById("test-rule"))
          .isInstanceOf(StorageOperationException.class);
    }
  }

  @Nested
  @DisplayName("createRule")
  class CreateRuleTests {

    @Test
    @DisplayName("should create rule successfully")
    void shouldCreateRuleSuccessfully() {
      // given
      CreateRuleRequest request =
          new CreateRuleRequest(
              "new-rule",
              "New Rule",
              true,
              "PER_IP",
              "ip",
              "REJECT_REQUEST",
              List.of(new RateBandRequest(60L, 100L, "100-per-minute")),
              "test-ruleset",
              List.of("api", "v1"),
              null);
      when(studioRuleRepository.findById("test-ruleset", "new-rule")).thenReturn(Optional.empty());
      when(studioRuleRepository.insertIfAbsent(any())).thenReturn(true);

      // when
      RuleResponse result = ruleService.createRule(request);

      // then
      assertThat(result.id()).isEqualTo("new-rule");
      assertThat(result.name()).isEqualTo("New Rule");
      assertThat(result.version()).isEqualTo(1L);
      assertThat(result.tags()).containsExactly("api", "v1");
      verify(studioRuleRepository).insertIfAbsent(any(RateLimitRule.class));
    }

    @Test
    @DisplayName("should throw RuleAlreadyExistsException when rule exists")
    void shouldThrowWhenRuleExists() {
      // given
      CreateRuleRequest request =
          createRequest("existing-rule", List.of(new RateBandRequest(60L, 100L, null)));
      when(studioRuleRepository.findById("test-ruleset", "existing-rule"))
          .thenReturn(Optional.of(createTestRule("existing-rule", "Existing", true)));

      // when/then
      assertThatThrownBy(() -> ruleService.createRule(request))
          .isInstanceOf(RuleAlreadyExistsException.class)
          .hasMessageContaining("existing-rule");
      verify(ruleRepository, never()).save(any());
    }

    @Test
    @DisplayName("should reject duplicate band windows")
    void shouldRejectDuplicateBandWindows() {
      // given
      CreateRuleRequest request =
          createRequest(
              "dup-rule",
              List.of(new RateBandRequest(60L, 100L, "a"), new RateBandRequest(60L, 10L, "b")));

      // when/then
      assertThatThrownBy(() -> ruleService.createRule(request))
          .isInstanceOf(InvalidRuleException.class)
          .hasMessageContaining("duplicate band window");
      verify(ruleRepository, never()).save(any());
    }

    @Test
    @DisplayName("should wrap storage failures")
    void shouldWrapStorageFailures() {
      // given
      CreateRuleRequest request =
          createRequest("new-rule", List.of(new RateBandRequest(60L, 100L, null)));
      when(studioRuleRepository.findById("test-ruleset", "new-rule"))
          .thenThrow(new IllegalStateException("mongo down"));

      // when/then
      assertThatThrownBy(() -> ruleService.createRule(request))
          .isInstanceOf(StorageOperationException.class);
    }
  }

  @Test
  void emptyTagsInEditPayloadAddsTagsToPreviouslyEmptyAttributes() {
    when(studioRuleRepository.findById("test-rule"))
        .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", true, 3L)));
    when(studioRuleRepository.replaceIfVersionMatches(any(RateLimitRule.class), eq(3L)))
        .thenReturn(true);
    UpdateRuleRequest request =
        new UpdateRuleRequest(
            "Test Rule",
            true,
            "PER_IP",
            "ip",
            "REJECT_REQUEST",
            List.of(new RateBandRequest(60L, 100L, "100-per-minute")),
            "test-ruleset",
            List.of(),
            Map.of(),
            3L);
    RuleResponse result = ruleService.updateRule("test-rule", request, null);
    assertThat(result.attributes()).containsEntry("tags", List.of());
    assertThat(result.attributes()).hasSize(1);
  }

  @Test
  void theAnswerNamesTheAttributesThatTheStoreKeeps() {
    RateLimitRule stored =
        RateLimitRule.builder("test-rule")
            .name("Test Rule")
            .scope(LimitScope.PER_IP)
            .keyStrategyId("ip")
            .ruleSetId("test-ruleset")
            .attributes(
                Map.of("owner", "team", "tags", List.of("a"), RuleVersions.VERSION_ATTRIBUTE, 3L))
            .addBand(RateLimitBand.builder(Duration.ofSeconds(120), 100).build())
            .build();
    when(studioRuleRepository.findById("test-rule")).thenReturn(Optional.of(stored));
    ArgumentCaptor<RateLimitRule> written = ArgumentCaptor.forClass(RateLimitRule.class);
    when(studioRuleRepository.replaceIfVersionMatches(written.capture(), eq(3L))).thenReturn(true);

    RuleResponse result = ruleService.updateRule("test-rule", updateRequest(3L), null);

    // The store gets what the request says and keeps the rest, which can be newer than this read.
    assertThat(written.getValue().getAttributes())
        .isEqualTo(Map.of(RuleVersions.VERSION_ATTRIBUTE, 4L));
    assertThat(result.tags()).containsExactly("a");
    assertThat(result.attributes()).isEqualTo(Map.of("owner", "team", "tags", List.of("a")));
  }

  @Nested
  @DisplayName("updateRule")
  class UpdateRuleTests {

    @Test
    @DisplayName("should update rule when the version matches")
    void shouldUpdateRuleWhenVersionMatches() {
      // given
      when(studioRuleRepository.findById("test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", true, 3L)));
      when(studioRuleRepository.replaceIfVersionMatches(any(RateLimitRule.class), eq(3L)))
          .thenReturn(true);

      // when
      RuleResponse result = ruleService.updateRule("test-rule", updateRequest(3L), null);

      // then
      assertThat(result.id()).isEqualTo("test-rule");
      assertThat(result.name()).isEqualTo("Updated Rule");
      assertThat(result.enabled()).isFalse();
      assertThat(result.version()).isEqualTo(4L);
    }

    @Test
    @DisplayName("should accept the version from the If-Match header")
    void shouldAcceptVersionFromIfMatchHeader() {
      // given
      when(studioRuleRepository.findById("test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", true, 2L)));
      when(studioRuleRepository.replaceIfVersionMatches(any(RateLimitRule.class), eq(2L)))
          .thenReturn(true);

      // when
      RuleResponse result = ruleService.updateRule("test-rule", updateRequest(null), 2L);

      // then
      assertThat(result.version()).isEqualTo(3L);
    }

    @Test
    @DisplayName("should require a version")
    void shouldRequireAVersion() {
      assertThatThrownBy(() -> ruleService.updateRule("test-rule", updateRequest(null), null))
          .isInstanceOf(InvalidRuleException.class)
          .hasMessageContaining("version");
      verify(studioRuleRepository, never()).replaceIfVersionMatches(any(), anyLong());
    }

    @Test
    @DisplayName("should return 409 semantics when the stored version differs")
    void shouldThrowWhenStoredVersionDiffers() {
      // given
      when(studioRuleRepository.findById("test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", true, 5L)));

      // when/then
      assertThatThrownBy(() -> ruleService.updateRule("test-rule", updateRequest(3L), null))
          .isInstanceOf(RuleVersionMismatchException.class)
          .hasMessageContaining("expected version 3")
          .hasMessageContaining("current version 5");
      verify(studioRuleRepository, never()).replaceIfVersionMatches(any(), anyLong());
    }

    @Test
    @DisplayName("should report the mismatch when the conditional write loses the race")
    void shouldReportMismatchWhenConditionalWriteFails() {
      // given
      when(studioRuleRepository.findById("test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", true, 3L)));
      when(studioRuleRepository.findById("test-ruleset", "test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", true, 9L)));
      when(studioRuleRepository.replaceIfVersionMatches(any(RateLimitRule.class), eq(3L)))
          .thenReturn(false);

      // when/then
      assertThatThrownBy(() -> ruleService.updateRule("test-rule", updateRequest(3L), null))
          .isInstanceOf(RuleVersionMismatchException.class)
          .hasMessageContaining("current version 9");
    }

    @Test
    @DisplayName("should throw RuleNotFoundException when rule does not exist")
    void shouldThrowWhenRuleDoesNotExist() {
      // given
      when(studioRuleRepository.findById("non-existent")).thenReturn(Optional.empty());

      // when/then
      assertThatThrownBy(() -> ruleService.updateRule("non-existent", updateRequest(1L), null))
          .isInstanceOf(RuleNotFoundException.class);
      verify(studioRuleRepository, never()).replaceIfVersionMatches(any(), anyLong());
    }

    @Test
    @DisplayName("should reject duplicate band windows")
    void shouldRejectDuplicateBandWindows() {
      // given
      when(studioRuleRepository.findById("test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", true, 1L)));
      UpdateRuleRequest request =
          new UpdateRuleRequest(
              "Updated Rule",
              true,
              "PER_IP",
              "ip",
              "REJECT_REQUEST",
              List.of(new RateBandRequest(60L, 100L, "a"), new RateBandRequest(60L, 5L, "b")),
              null,
              null,
              null,
              1L);

      // when/then
      assertThatThrownBy(() -> ruleService.updateRule("test-rule", request, null))
          .isInstanceOf(InvalidRuleException.class)
          .hasMessageContaining("duplicate band window");
    }

    @Test
    @DisplayName("should wrap storage failures of the conditional write")
    void shouldWrapStorageFailures() {
      // given
      when(studioRuleRepository.findById("test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", true, 1L)));
      when(studioRuleRepository.replaceIfVersionMatches(any(RateLimitRule.class), eq(1L)))
          .thenThrow(new IllegalStateException("mongo down"));

      // when/then
      assertThatThrownBy(() -> ruleService.updateRule("test-rule", updateRequest(1L), null))
          .isInstanceOf(StorageOperationException.class);
    }
  }

  @Nested
  @DisplayName("deleteRule")
  class DeleteRuleTests {

    @Test
    @DisplayName("should delete rule successfully")
    void shouldDeleteRuleSuccessfully() {
      // given
      when(studioRuleRepository.findById("test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test", true)));
      when(studioRuleRepository.deleteById("test-ruleset", "test-rule")).thenReturn(true);

      // when
      ruleService.deleteRule("test-rule");

      // then
      verify(studioRuleRepository).deleteById("test-ruleset", "test-rule");
    }

    @Test
    @DisplayName("should throw RuleNotFoundException when rule does not exist")
    void shouldThrowWhenRuleDoesNotExist() {
      // given
      when(studioRuleRepository.findById("non-existent")).thenReturn(Optional.empty());

      // when/then
      assertThatThrownBy(() -> ruleService.deleteRule("non-existent"))
          .isInstanceOf(RuleNotFoundException.class);
    }

    @Test
    @DisplayName("should wrap storage failures")
    void shouldWrapStorageFailures() {
      // given
      when(studioRuleRepository.findById("test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test", true)));
      when(studioRuleRepository.deleteById("test-ruleset", "test-rule"))
          .thenThrow(new IllegalStateException("mongo down"));

      // when/then
      assertThatThrownBy(() -> ruleService.deleteRule("test-rule"))
          .isInstanceOf(StorageOperationException.class);
    }
  }

  @Nested
  @DisplayName("toggleRule")
  class ToggleRuleTests {

    @Test
    @DisplayName("should toggle rule from enabled to disabled and bump the version")
    void shouldToggleFromEnabledToDisabled() {
      // given
      RateLimitRule rule = createTestRule("test-rule", "Test Rule", true, 4L);
      when(studioRuleRepository.findById("test-rule")).thenReturn(Optional.of(rule));
      when(studioRuleRepository.replaceIfVersionMatches(any(RateLimitRule.class), eq(4L)))
          .thenReturn(true);

      // when
      RuleResponse result = ruleService.toggleRule("test-rule", null);

      // then
      assertThat(result.enabled()).isFalse();
      assertThat(result.version()).isEqualTo(5L);
      verify(ruleRepository, never()).save(any(RateLimitRule.class));
    }

    @Test
    @DisplayName("should toggle rule from disabled to enabled")
    void shouldToggleFromDisabledToEnabled() {
      // given
      RateLimitRule rule = createTestRule("test-rule", "Test Rule", false);
      when(studioRuleRepository.findById("test-rule")).thenReturn(Optional.of(rule));
      when(studioRuleRepository.replaceIfVersionMatches(any(RateLimitRule.class), eq(1L)))
          .thenReturn(true);

      // when
      RuleResponse result = ruleService.toggleRule("test-rule", null);

      // then
      assertThat(result.enabled()).isTrue();
    }

    @Test
    @DisplayName("should treat a rule without a version as version 0")
    void shouldTreatMissingVersionAsZero() {
      // given
      RateLimitRule rule = createTestRule("legacy-rule", "Legacy", true, null);
      when(studioRuleRepository.findById("legacy-rule")).thenReturn(Optional.of(rule));
      when(studioRuleRepository.replaceIfVersionMatches(
              any(RateLimitRule.class), eq(RuleVersions.INITIAL_VERSION)))
          .thenReturn(true);

      // when
      RuleResponse result = ruleService.toggleRule("legacy-rule", null);

      // then
      assertThat(result.version()).isEqualTo(1L);
    }

    @Test
    @DisplayName("should throw RuleNotFoundException when rule does not exist")
    void shouldThrowWhenRuleDoesNotExist() {
      // given
      when(studioRuleRepository.findById("non-existent")).thenReturn(Optional.empty());

      // when/then
      assertThatThrownBy(() -> ruleService.toggleRule("non-existent", null))
          .isInstanceOf(RuleNotFoundException.class);
      verify(studioRuleRepository, never()).replaceIfVersionMatches(any(), anyLong());
    }

    @Test
    @DisplayName("should not switch a rule back on that somebody else switched off meanwhile")
    void shouldRefuseToToggleARuleThatChangedSinceItWasSeen() {
      // given
      when(studioRuleRepository.findById("test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", false, 5L)));

      // when and then
      assertThatThrownBy(() -> ruleService.toggleRule("test-rule", 4L))
          .isInstanceOf(RuleVersionMismatchException.class)
          .satisfies(
              thrown -> {
                RuleVersionMismatchException mismatch = (RuleVersionMismatchException) thrown;
                assertThat(mismatch.getExpectedVersion()).isEqualTo(4L);
                assertThat(mismatch.getActualVersion()).isEqualTo(5L);
              });
      verify(studioRuleRepository, never()).replaceIfVersionMatches(any(), anyLong());
    }

    @Test
    @DisplayName("should report 409 semantics when the compare-and-set loses the race")
    void shouldReportConflictWhenCompareAndSetFails() {
      // given - the rule is read at version 4 but stored at 7 by the time the write happens
      when(studioRuleRepository.findById("test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", true, 4L)));
      when(studioRuleRepository.findById("test-ruleset", "test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", false, 7L)));
      when(studioRuleRepository.replaceIfVersionMatches(any(RateLimitRule.class), eq(4L)))
          .thenReturn(false);

      // when/then
      assertThatThrownBy(() -> ruleService.toggleRule("test-rule", 4L))
          .isInstanceOf(RuleVersionMismatchException.class)
          .satisfies(
              thrown -> {
                RuleVersionMismatchException mismatch = (RuleVersionMismatchException) thrown;
                assertThat(mismatch.getExpectedVersion()).isEqualTo(4L);
                assertThat(mismatch.getActualVersion()).isEqualTo(7L);
              });
      verify(ruleRepository, never()).save(any(RateLimitRule.class));
    }

    @Test
    @DisplayName("should wrap storage failures of the compare-and-set write")
    void shouldWrapStorageFailures() {
      // given
      when(studioRuleRepository.findById("test-rule"))
          .thenReturn(Optional.of(createTestRule("test-rule", "Test Rule", true, 4L)));
      when(studioRuleRepository.replaceIfVersionMatches(any(RateLimitRule.class), eq(4L)))
          .thenThrow(new IllegalStateException("mongo down"));

      // when/then
      assertThatThrownBy(() -> ruleService.toggleRule("test-rule", null))
          .isInstanceOf(StorageOperationException.class);
    }
  }

  @Nested
  @DisplayName("getRulesByRuleSetId")
  class GetRulesByRuleSetIdTests {

    @Test
    @DisplayName("should return rules for rule set")
    void shouldReturnRulesForRuleSet() {
      // given
      List<RateLimitRule> rules =
          List.of(
              createTestRule("rule-1", "Rule 1", true), createTestRule("rule-2", "Rule 2", true));
      when(studioRuleRepository.findPage("test-ruleset", 0, Integer.MAX_VALUE)).thenReturn(rules);

      // when
      List<RuleResponse> result = ruleService.getRulesByRuleSetId("test-ruleset");

      // then
      assertThat(result).hasSize(2);
    }

    @Test
    @DisplayName("should wrap storage failures")
    void shouldWrapStorageFailures() {
      // given
      when(studioRuleRepository.findPage("set", 0, Integer.MAX_VALUE))
          .thenThrow(new IllegalStateException("mongo down"));

      // when/then
      assertThatThrownBy(() -> ruleService.getRulesByRuleSetId("set"))
          .isInstanceOf(StorageOperationException.class);
    }
  }

  @Nested
  @DisplayName("deleteByRuleSetId")
  class DeleteByRuleSetIdTests {

    @Test
    @DisplayName("should delete all rules in rule set")
    void shouldDeleteAllRulesInRuleSet() {
      // given
      when(ruleRepository.deleteByRuleSetId("test-ruleset")).thenReturn(3);

      // when
      int count = ruleService.deleteByRuleSetId("test-ruleset");

      // then
      assertThat(count).isEqualTo(3);
      verify(ruleRepository).deleteByRuleSetId("test-ruleset");
    }

    @Test
    @DisplayName("should wrap storage failures")
    void shouldWrapStorageFailures() {
      // given
      when(ruleRepository.deleteByRuleSetId("set")).thenThrow(new IllegalStateException("boom"));

      // when/then
      assertThatThrownBy(() -> ruleService.deleteByRuleSetId("set"))
          .isInstanceOf(StorageOperationException.class);
    }
  }

  @Nested
  @DisplayName("importRules")
  class ImportRulesTests {

    @Test
    void laterDomainValidationFailureReturns400WithoutAnyWriteOrReload() throws Exception {
      CreateRuleRequest normal =
          createRequest("normal-first", List.of(new RateBandRequest(60L, 100L, "minute")));
      CreateRuleRequest invalid =
          createRequest(
              "invalid-second",
              List.of(
                  new RateBandRequest(60L, 100L, "same-key"),
                  new RateBandRequest(120L, 100L, "same-key")));
      // Let a premature insert succeed, so the regression detects partial writes too.
      org.mockito.Mockito.lenient()
          .when(studioRuleRepository.insertIfAbsent(any()))
          .thenReturn(true);
      RuleChangeNotifier notifier = org.mockito.Mockito.mock(RuleChangeNotifier.class);
      RuleChangeAspect aspect = new RuleChangeAspect(notifier);
      AspectJProxyFactory proxyFactory = new AspectJProxyFactory(ruleService);
      proxyFactory.addAspect(aspect);
      RuleService proxied = proxyFactory.getProxy();
      try {
        var mvc =
            MockMvcBuilders.standaloneSetup(
                    new RuleController(proxied, org.mockito.Mockito.mock(AuditService.class)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        var response =
            mvc.perform(
                    post("/api/rules/import")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                            new ObjectMapper()
                                .writeValueAsString(
                                    new ImportRulesRequest(List.of(normal, invalid)))))
                .andReturn()
                .getResponse();
        assertAll(
            () -> assertThat(response.getStatus()).isEqualTo(400),
            () ->
                assertThat(response.getContentAsString())
                    .contains("rules[1]", "Duplicate band key label"),
            () -> verify(studioRuleRepository, never()).insertIfAbsent(any()),
            () -> verify(studioRuleRepository, never()).replaceIfVersionMatches(any(), anyLong()),
            () -> verify(ruleRepository, never()).save(any()),
            () -> verifyNoInteractions(notifier));
      } finally {
        aspect.shutdown();
      }
    }

    @Test
    @DisplayName("should create unknown rules and update existing ones")
    void shouldCreateAndUpdate() {
      // given
      CreateRuleRequest newRule =
          createRequest("new-rule", List.of(new RateBandRequest(60L, 100L, null)));
      CreateRuleRequest existingRule =
          createRequest("existing-rule", List.of(new RateBandRequest(60L, 100L, null)));
      when(studioRuleRepository.findById("test-ruleset", "new-rule")).thenReturn(Optional.empty());
      when(studioRuleRepository.findById("test-ruleset", "existing-rule"))
          .thenReturn(Optional.of(createTestRule("existing-rule", "Existing", true, 6L)));

      when(studioRuleRepository.insertIfAbsent(any())).thenReturn(true);
      when(studioRuleRepository.replaceIfVersionMatches(any(), eq(6L))).thenReturn(true);

      // when
      ImportResultResponse result = ruleService.importRules(List.of(newRule, existingRule));

      // then
      assertThat(result.total()).isEqualTo(2);
      assertThat(result.created()).isEqualTo(1);
      assertThat(result.updated()).isEqualTo(1);
      verify(studioRuleRepository).insertIfAbsent(any());
      verify(studioRuleRepository).replaceIfVersionMatches(any(), eq(6L));
      verify(ruleRepository, never()).save(any());
    }

    @Test
    @DisplayName("should reject duplicate ids inside the payload")
    void shouldRejectDuplicateIds() {
      // given
      CreateRuleRequest rule =
          createRequest("rule-1", List.of(new RateBandRequest(60L, 100L, null)));

      // when/then
      assertThatThrownBy(() -> ruleService.importRules(List.of(rule, rule)))
          .isInstanceOf(InvalidRuleException.class)
          .hasMessageContaining("duplicate rule id");
      verify(ruleRepository, never()).save(any());
    }

    @Test
    @DisplayName("should reject an entry with duplicate band windows")
    void shouldRejectDuplicateBands() {
      // given
      CreateRuleRequest rule =
          createRequest(
              "rule-1",
              List.of(new RateBandRequest(60L, 100L, "a"), new RateBandRequest(60L, 1L, "b")));

      // when/then
      assertThatThrownBy(() -> ruleService.importRules(List.of(rule)))
          .isInstanceOf(InvalidRuleException.class)
          .hasMessageContaining("duplicate band window");
    }

    @Test
    @DisplayName("should wrap storage failures")
    void shouldWrapStorageFailures() {
      // given
      CreateRuleRequest rule =
          createRequest("rule-1", List.of(new RateBandRequest(60L, 100L, null)));
      when(studioRuleRepository.findById("test-ruleset", "rule-1"))
          .thenThrow(new IllegalStateException("mongo down"));

      // when/then
      assertThatThrownBy(() -> ruleService.importRules(List.of(rule)))
          .isInstanceOf(StorageOperationException.class);
    }
  }

  @Nested
  @DisplayName("simulate")
  class SimulateTests {

    private RateLimitRule multiBandRule() {
      RateLimitRule.Builder builder =
          RateLimitRule.builder("multi")
              .name("Multi band")
              .enabled(true)
              .scope(LimitScope.PER_IP)
              .keyStrategyId("ip")
              .onLimitExceedPolicy(OnLimitExceedPolicy.REJECT_REQUEST)
              .attributes(Map.of(RuleVersions.VERSION_ATTRIBUTE, 1L));
      builder.addBand(RateLimitBand.builder(Duration.ofSeconds(1), 10).label("burst").build());
      builder.addBand(RateLimitBand.builder(Duration.ofSeconds(60), 100).label("minute").build());
      return builder.build();
    }

    @Test
    @DisplayName("should allow a burst that fits into every band")
    void shouldAllowBurstWithinCapacity() {
      // given
      when(studioRuleRepository.findById("multi")).thenReturn(Optional.of(multiBandRule()));

      // when - 1 second window: burst band offers 10 + 10 = 20 tokens, minute band 100 + 1 = 101
      SimulationResponse result = ruleService.simulate("multi", new SimulateRequest(15L, 1L));

      // then
      assertThat(result.allowed()).isTrue();
      assertThat(result.bands()).hasSize(2);
      assertThat(result.bands().get(0).available()).isEqualTo(20L);
      assertThat(result.bands().get(0).exceeded()).isFalse();
      assertThat(result.consumed()).isEqualTo(15L);
      assertThat(result.remaining()).isEqualTo(5L);
    }

    @Test
    @DisplayName("should deny a burst that exceeds the most restrictive band")
    void shouldDenyBurstAboveCapacity() {
      // given
      when(studioRuleRepository.findById("multi")).thenReturn(Optional.of(multiBandRule()));

      // when
      SimulationResponse result = ruleService.simulate("multi", new SimulateRequest(50L, 1L));

      // then
      assertThat(result.allowed()).isFalse();
      assertThat(result.bands().get(0).exceeded()).isTrue();
      assertThat(result.bands().get(1).exceeded()).isFalse();
      assertThat(result.consumed()).isEqualTo(20L);
      assertThat(result.remaining()).isZero();
    }

    @Test
    @DisplayName("should scale the allowance with the simulated window")
    void shouldScaleWithWindow() {
      // given
      when(studioRuleRepository.findById("multi")).thenReturn(Optional.of(multiBandRule()));

      // when - 60 seconds: burst band refills 600 tokens, minute band 100
      SimulationResponse result = ruleService.simulate("multi", new SimulateRequest(150L, 60L));

      // then
      assertThat(result.bands().get(0).available()).isEqualTo(610L);
      assertThat(result.bands().get(1).available()).isEqualTo(200L);
      assertThat(result.allowed()).isTrue();
    }

    @Test
    @DisplayName("should throw RuleNotFoundException when rule does not exist")
    void shouldThrowWhenRuleDoesNotExist() {
      // given
      when(studioRuleRepository.findById("missing")).thenReturn(Optional.empty());

      // when/then
      assertThatThrownBy(() -> ruleService.simulate("missing", new SimulateRequest(1L, 1L)))
          .isInstanceOf(RuleNotFoundException.class);
    }
  }

  @Nested
  @DisplayName("band algorithm")
  class BandAlgorithmTests {

    private RateLimitRule ruleWith(RateLimitBand band) {
      return RateLimitRule.builder("algo")
          .name("Algorithm rule")
          .enabled(true)
          .scope(LimitScope.PER_IP)
          .keyStrategyId("ip")
          .onLimitExceedPolicy(OnLimitExceedPolicy.REJECT_REQUEST)
          .ruleSetId("test-ruleset")
          .attributes(Map.of(RuleVersions.VERSION_ATTRIBUTE, 1L))
          .addBand(band)
          .build();
    }

    private RateLimitBand slidingMinute() {
      return RateLimitBand.builder(Duration.ofSeconds(60), 100)
          .label("minute")
          .algorithm(RateLimitAlgorithm.SLIDING_WINDOW)
          .build();
    }

    private UpdateRuleRequest bandUpdate(RateBandRequest band) {
      return new UpdateRuleRequest(
          "Algorithm rule",
          true,
          "PER_IP",
          "ip",
          "REJECT_REQUEST",
          List.of(band),
          null,
          null,
          null,
          1L);
    }

    private RateLimitRule replaced() {
      ArgumentCaptor<RateLimitRule> rule = ArgumentCaptor.forClass(RateLimitRule.class);
      verify(studioRuleRepository).replaceIfVersionMatches(rule.capture(), eq(1L));
      return rule.getValue();
    }

    @Test
    @DisplayName("should store and return the algorithm chosen at creation")
    void shouldStoreChosenAlgorithmOnCreate() {
      when(studioRuleRepository.findById("test-ruleset", "algo")).thenReturn(Optional.empty());
      when(studioRuleRepository.insertIfAbsent(any())).thenReturn(true);

      RuleResponse result =
          ruleService.createRule(
              createRequest(
                  "algo", List.of(new RateBandRequest(60L, 100L, "minute", "SLIDING_WINDOW"))));

      ArgumentCaptor<RateLimitRule> inserted = ArgumentCaptor.forClass(RateLimitRule.class);
      verify(studioRuleRepository).insertIfAbsent(inserted.capture());
      assertThat(inserted.getValue().getBands().getFirst().getAlgorithm())
          .isEqualTo(RateLimitAlgorithm.SLIDING_WINDOW);
      assertThat(result.bands().getFirst().algorithm()).isEqualTo("SLIDING_WINDOW");
    }

    @Test
    @DisplayName("should use the token bucket when a new band has no algorithm")
    void shouldDefaultNewBandToTokenBucket() {
      when(studioRuleRepository.findById("test-ruleset", "algo")).thenReturn(Optional.empty());
      when(studioRuleRepository.insertIfAbsent(any())).thenReturn(true);

      RuleResponse result =
          ruleService.createRule(
              createRequest("algo", List.of(new RateBandRequest(60L, 100L, "minute"))));

      assertThat(result.bands().getFirst().algorithm()).isEqualTo("TOKEN_BUCKET");
      assertThat(result.bands().getFirst().quotaPeriod()).isNull();
    }

    @Test
    @DisplayName("should keep the stored algorithm when an update omits it")
    void shouldKeepStoredAlgorithmOnUpdate() {
      when(studioRuleRepository.findById("algo"))
          .thenReturn(Optional.of(ruleWith(slidingMinute())));
      when(studioRuleRepository.replaceIfVersionMatches(any(), eq(1L))).thenReturn(true);

      RuleResponse result =
          ruleService.updateRule("algo", bandUpdate(new RateBandRequest(60L, 50L, "minute")), null);

      assertThat(replaced().getBands().getFirst().getAlgorithm())
          .isEqualTo(RateLimitAlgorithm.SLIDING_WINDOW);
      assertThat(result.bands().getFirst().algorithm()).isEqualTo("SLIDING_WINDOW");
      assertThat(result.bands().getFirst().capacity()).isEqualTo(50L);
    }

    @Test
    @DisplayName("should change the algorithm when an update names one")
    void shouldChangeAlgorithmOnUpdate() {
      when(studioRuleRepository.findById("algo"))
          .thenReturn(Optional.of(ruleWith(slidingMinute())));
      when(studioRuleRepository.replaceIfVersionMatches(any(), eq(1L))).thenReturn(true);

      RuleResponse result =
          ruleService.updateRule(
              "algo", bandUpdate(new RateBandRequest(60L, 100L, "minute", "FIXED_WINDOW")), null);

      assertThat(replaced().getBands().getFirst().getAlgorithm())
          .isEqualTo(RateLimitAlgorithm.FIXED_WINDOW);
      assertThat(result.bands().getFirst().algorithm()).isEqualTo("FIXED_WINDOW");
    }

    @Test
    @DisplayName("should expose the algorithm and the calendar quota period")
    void shouldExposeAlgorithmAndQuotaPeriod() {
      when(studioRuleRepository.findById("algo"))
          .thenReturn(
              Optional.of(
                  ruleWith(
                      RateLimitBand.builder(Duration.ofDays(1), 1000)
                          .label("daily")
                          .algorithm(RateLimitAlgorithm.FIXED_WINDOW)
                          .quotaPeriod(QuotaPeriod.DAILY)
                          .build())));

      RuleResponse result = ruleService.getRuleById("algo");

      assertThat(result.bands().getFirst().algorithm()).isEqualTo("FIXED_WINDOW");
      assertThat(result.bands().getFirst().quotaPeriod()).isEqualTo("DAILY");
    }

    @Test
    @DisplayName("should report an unknown algorithm as a bad request without writing")
    void shouldRejectUnknownAlgorithm() {
      when(studioRuleRepository.findById("test-ruleset", "algo")).thenReturn(Optional.empty());

      assertThatThrownBy(
              () ->
                  ruleService.createRule(
                      createRequest(
                          "algo", List.of(new RateBandRequest(60L, 100L, "m", "LEAKY_BUCKET")))))
          .isInstanceOf(InvalidRuleException.class)
          .hasMessageContaining("LEAKY_BUCKET");
      verify(studioRuleRepository, never()).insertIfAbsent(any());
    }

    @Test
    @DisplayName("should report a band the core model refuses as a bad request")
    void shouldRejectBandRefusedByCoreModel() {
      when(studioRuleRepository.findById("test-ruleset", "algo")).thenReturn(Optional.empty());

      assertThatThrownBy(
              () ->
                  ruleService.createRule(
                      createRequest("algo", List.of(new RateBandRequest(60L, 0L, "m")))))
          .isInstanceOf(InvalidRuleException.class);
      verify(studioRuleRepository, never()).insertIfAbsent(any());
    }

    @Test
    @DisplayName("should keep the stored algorithm when an imported band omits it")
    void shouldKeepStoredAlgorithmOnImport() {
      when(studioRuleRepository.findById("test-ruleset", "algo"))
          .thenReturn(Optional.of(ruleWith(slidingMinute())));
      when(studioRuleRepository.replaceIfVersionMatches(any(), eq(1L))).thenReturn(true);

      ruleService.importRules(
          List.of(createRequest("algo", List.of(new RateBandRequest(60L, 100L, "minute")))));

      assertThat(replaced().getBands().getFirst().getAlgorithm())
          .isEqualTo(RateLimitAlgorithm.SLIDING_WINDOW);
    }

    @Test
    @DisplayName("should refuse an import rename without an algorithm on a sliding window band")
    void shouldRefuseImportThatWouldResetStoredAlgorithm() {
      when(studioRuleRepository.findById("test-ruleset", "algo"))
          .thenReturn(Optional.of(ruleWith(slidingMinute())));

      assertThatThrownBy(
              () ->
                  ruleService.importRules(
                      List.of(
                          createRequest(
                              "algo", List.of(new RateBandRequest(60L, 100L, "per-minute"))))))
          .isInstanceOf(InvalidRuleException.class)
          .hasMessageContaining("SLIDING_WINDOW");
      verify(studioRuleRepository, never()).validateReplace(any(), anyLong());
      verify(studioRuleRepository, never()).replaceIfVersionMatches(any(), anyLong());
    }

    @Test
    @DisplayName("should name the rule and its position in an import refusal")
    void shouldNameTheRuleInImportRefusal() {
      when(studioRuleRepository.findById("test-ruleset", "fresh")).thenReturn(Optional.empty());
      when(studioRuleRepository.findById("test-ruleset", "algo"))
          .thenReturn(Optional.of(ruleWith(slidingMinute())));

      assertThatThrownBy(
              () ->
                  ruleService.importRules(
                      List.of(
                          createRequest("fresh", List.of(new RateBandRequest(60L, 100L, "m"))),
                          createRequest(
                              "algo", List.of(new RateBandRequest(60L, 100L, "per-minute"))))))
          .isInstanceOfSatisfying(
              InvalidRuleException.class,
              refusal -> {
                assertThat(refusal.getField()).isEqualTo("rules[1].bands");
                assertThat(refusal.getMessage()).contains("rule algo:", "SLIDING_WINDOW");
              });
      verify(studioRuleRepository, never()).insertIfAbsent(any());
    }

    @Test
    @DisplayName("should name the rule in an import validation refusal")
    void shouldNameTheRuleInImportValidationRefusal() {
      assertThatThrownBy(
              () ->
                  ruleService.importRules(
                      List.of(
                          createRequest("fine", List.of(new RateBandRequest(60L, 100L, "m"))),
                          createRequest(
                              "twice",
                              List.of(
                                  new RateBandRequest(60L, 100L, "a"),
                                  new RateBandRequest(60L, 50L, "b"))))))
          .isInstanceOfSatisfying(
              InvalidRuleException.class,
              refusal -> {
                assertThat(refusal.getField()).isEqualTo("rules[1].bands");
                assertThat(refusal.getMessage()).contains("rule twice:", "duplicate band window");
              });
      verify(studioRuleRepository, never()).insertIfAbsent(any());
    }

    @Test
    @DisplayName("should import into an empty store without the calendar period or bucket count")
    void shouldImportReadOnlySettingsOnlyFromStoredBands() {
      when(studioRuleRepository.findById("test-ruleset", "algo")).thenReturn(Optional.empty());
      when(studioRuleRepository.insertIfAbsent(any())).thenReturn(true);

      ruleService.importRules(
          List.of(
              createRequest(
                  "algo",
                  List.of(
                      new RateBandRequest(86400L, 1000L, "daily", "FIXED_WINDOW"),
                      new RateBandRequest(60L, 100L, "minute", "SLIDING_WINDOW")))));

      ArgumentCaptor<RateLimitRule> inserted = ArgumentCaptor.forClass(RateLimitRule.class);
      verify(studioRuleRepository).insertIfAbsent(inserted.capture());
      RateLimitBand daily = inserted.getValue().getBands().get(0);
      RateLimitBand minute = inserted.getValue().getBands().get(1);
      assertThat(daily.getAlgorithm()).isEqualTo(RateLimitAlgorithm.FIXED_WINDOW);
      assertThat(daily.getQuotaPeriod()).isNull();
      assertThat(minute.getAlgorithm()).isEqualTo(RateLimitAlgorithm.SLIDING_WINDOW);
      assertThat(minute.getSlidingWindowBuckets()).isEqualTo(10);
    }

    @Test
    @DisplayName("should name the algorithm of each simulated band")
    void shouldNameAlgorithmInSimulation() {
      when(studioRuleRepository.findById("algo"))
          .thenReturn(Optional.of(ruleWith(slidingMinute())));

      SimulationResponse result = ruleService.simulate("algo", new SimulateRequest(10L, 1L));

      assertThat(result.bands().getFirst().algorithm()).isEqualTo("SLIDING_WINDOW");
      assertThat(result.bands().getFirst().available()).isEqualTo(101L);
    }
  }
}
