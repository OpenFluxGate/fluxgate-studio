package org.fluxgate.studio.admin.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.fluxgate.core.config.LimitScope;
import org.fluxgate.core.config.OnLimitExceedPolicy;
import org.fluxgate.core.config.QuotaPeriod;
import org.fluxgate.core.config.RateLimitAlgorithm;
import org.fluxgate.core.config.RateLimitBand;
import org.fluxgate.core.config.RateLimitRule;
import org.fluxgate.core.config.RuleMatcher;
import org.fluxgate.core.spi.RateLimitRuleRepository;
import org.fluxgate.studio.admin.dto.request.CreateRuleRequest;
import org.fluxgate.studio.admin.dto.request.RateBandRequest;
import org.fluxgate.studio.admin.dto.request.UpdateRuleRequest;
import org.fluxgate.studio.admin.dto.response.RuleResponse;
import org.fluxgate.studio.admin.exception.InvalidRuleException;
import org.fluxgate.studio.admin.service.RuleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DelegatingStudioRuleRepositoryTest {

  @Mock private RateLimitRuleRepository ruleRepository;

  private DelegatingStudioRuleRepository repository;

  @BeforeEach
  void setUp() {
    repository = new DelegatingStudioRuleRepository(ruleRepository);
  }

  private RateLimitRule rule(String id, boolean enabled, String ruleSetId, Long version) {
    RateLimitRule.Builder builder =
        RateLimitRule.builder(id)
            .name("Rule " + id)
            .enabled(enabled)
            .scope(LimitScope.PER_IP)
            .keyStrategyId("ip")
            .onLimitExceedPolicy(OnLimitExceedPolicy.REJECT_REQUEST)
            .ruleSetId(ruleSetId)
            .addBand(RateLimitBand.builder(Duration.ofSeconds(60), 100).build());
    if (version != null) {
      builder.attributes(Map.of(RuleVersions.VERSION_ATTRIBUTE, version));
    }
    return builder.build();
  }

  @Test
  @DisplayName("should page in memory ordered by rule id")
  void shouldPageInMemory() {
    // given
    when(ruleRepository.findAll())
        .thenReturn(
            List.of(
                rule("rule-3", true, "set-a", 1L),
                rule("rule-1", true, "set-a", 1L),
                rule("rule-2", true, "set-a", 1L)));

    // when
    List<RateLimitRule> page = repository.findPage(null, 1, 1);

    // then
    assertThat(page).extracting(RateLimitRule::getId).containsExactly("rule-2");
  }

  @Test
  @DisplayName("should page within a rule set")
  void shouldPageWithinRuleSet() {
    // given
    when(ruleRepository.findByRuleSetId("set-a"))
        .thenReturn(List.of(rule("rule-1", true, "set-a", 1L)));

    // when
    List<RateLimitRule> page = repository.findPage("set-a", 0, 10);

    // then
    assertThat(page).hasSize(1);
    verify(ruleRepository, never()).findAll();
  }

  @Test
  @DisplayName("should count all rules or the rules of a rule set")
  void shouldCount() {
    // given
    when(ruleRepository.findAll()).thenReturn(List.of(rule("rule-1", true, "set-a", 1L)));
    when(ruleRepository.findByRuleSetId("set-b")).thenReturn(List.of());

    // when/then
    assertThat(repository.count(null)).isEqualTo(1L);
    assertThat(repository.count("set-b")).isZero();
  }

  @Test
  @DisplayName("should compute statistics in memory")
  void shouldComputeStatistics() {
    // given
    when(ruleRepository.findAll())
        .thenReturn(
            List.of(
                rule("rule-1", true, "set-a", 1L),
                rule("rule-2", true, "set-a", 1L),
                rule("rule-3", false, "set-b", 1L),
                rule("rule-4", true, null, 1L),
                rule("rule-5", false, "", 1L)));

    // when
    RuleStatistics statistics = repository.statistics();

    // then
    assertThat(statistics.totalRules()).isEqualTo(5L);
    assertThat(statistics.activeRules()).isEqualTo(3L);
    assertThat(statistics.disabledRules()).isEqualTo(2L);
    assertThat(statistics.totalRuleSets()).isEqualTo(2L);
  }

  @Test
  @DisplayName("should replace when the stored version matches")
  void shouldReplaceWhenVersionMatches() {
    // given
    when(ruleRepository.findAll()).thenReturn(List.of(rule("rule-1", true, "set-a", 2L)));

    // when
    boolean replaced = repository.replaceIfVersionMatches(rule("rule-1", true, "set-a", 3L), 2L);

    // then
    assertThat(replaced).isTrue();
    verify(ruleRepository).save(any(RateLimitRule.class));
  }

  @Test
  @DisplayName("should keep what the new rule does not name")
  void shouldKeepWhatTheNewRuleDoesNotName() {
    RuleMatcher matcher = RuleMatcher.builder().methods(Set.of("POST")).build();
    RateLimitRule stored =
        RateLimitRule.builder("rule-1")
            .name("Before")
            .scope(LimitScope.PER_USER)
            .keyStrategyId("userId")
            .ruleSetId("set-a")
            .attributes(Map.of("owner", "team", "tier", 1, RuleVersions.VERSION_ATTRIBUTE, 2L))
            .priority(7)
            .matcher(matcher)
            .addBand(RateLimitBand.builder(Duration.ofSeconds(10), 1).build())
            .build();
    when(ruleRepository.findAll()).thenReturn(List.of(stored));
    RateLimitRule wanted = rule("rule-1", false, "set-a", 3L);

    assertThat(repository.replaceIfVersionMatches(wanted, 2L)).isTrue();

    ArgumentCaptor<RateLimitRule> saved = ArgumentCaptor.forClass(RateLimitRule.class);
    verify(ruleRepository).save(saved.capture());
    assertThat(saved.getValue().getAttributes())
        .isEqualTo(Map.of("owner", "team", "tier", 1, RuleVersions.VERSION_ATTRIBUTE, 3L));
    assertThat(saved.getValue().getPriority()).isEqualTo(7);
    assertThat(saved.getValue().getMatcher()).isEqualTo(matcher);
    assertThat(saved.getValue())
        .usingRecursiveComparison()
        .ignoringFields("attributes", "priority", "matcher")
        .isEqualTo(wanted);
  }

  @Test
  @DisplayName("should refuse to replace when the stored version differs")
  void shouldRefuseOnVersionMismatch() {
    // given
    when(ruleRepository.findAll()).thenReturn(List.of(rule("rule-1", true, "set-a", 5L)));

    // when/then
    assertThat(repository.replaceIfVersionMatches(rule("rule-1", true, "set-a", 3L), 2L)).isFalse();
    verify(ruleRepository, never()).save(any());
  }

  @Test
  @DisplayName("should refuse to replace a rule that no longer exists")
  void shouldRefuseWhenRuleIsGone() {
    // given
    when(ruleRepository.findAll()).thenReturn(List.of());

    // when/then
    assertThat(repository.replaceIfVersionMatches(rule("rule-1", true, "set-a", 3L), 2L)).isFalse();
    verify(ruleRepository, never()).save(any());
  }

  @Test
  void fallbackFindsNullPairButRefusesAmbiguousGlobalWrites() {
    var assigned = rule("shared", true, "a", 1L);
    var unassigned = rule("shared", true, null, 1L);
    when(ruleRepository.findAll()).thenReturn(List.of(assigned, unassigned));
    assertThat(repository.findById(null, "shared")).contains(unassigned);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> repository.deleteById("a", "shared"))
        .isInstanceOf(org.fluxgate.studio.admin.exception.AmbiguousRuleException.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> repository.replaceIfVersionMatches(assigned, 1L))
        .isInstanceOf(org.fluxgate.studio.admin.exception.AmbiguousRuleException.class);
    verify(ruleRepository, never()).deleteById(org.mockito.ArgumentMatchers.anyString());
    verify(ruleRepository, never()).save(any());
  }

  @Test
  void fallbackRejectsDuplicateGlobalIdentityWithoutClaimingScopedPersistence() {
    when(ruleRepository.existsById("shared")).thenReturn(true);
    assertThat(repository.insertIfAbsent(rule("shared", true, "new-set", 1L))).isFalse();
    verify(ruleRepository, never()).save(any());
  }

  private void storeCalendarRule() {
    storeCalendarRule("daily");
  }

  private void storeCalendarRule(String label, RateLimitBand... others) {
    RateLimitRule.Builder builder =
        RateLimitRule.builder("daily-rule")
            .name("Daily")
            .enabled(true)
            .scope(LimitScope.PER_IP)
            .keyStrategyId("ip")
            .onLimitExceedPolicy(OnLimitExceedPolicy.REJECT_REQUEST)
            .ruleSetId("set-a")
            .attributes(Map.of(RuleVersions.VERSION_ATTRIBUTE, 1L))
            .addBand(
                RateLimitBand.builder(Duration.ofDays(1), 1000)
                    .label(label)
                    .algorithm(RateLimitAlgorithm.FIXED_WINDOW)
                    .quotaPeriod(QuotaPeriod.DAILY)
                    .build());
    for (RateLimitBand other : others) {
      builder.addBand(other);
    }
    RateLimitRule rule = builder.build();
    when(ruleRepository.findByRuleSetId("set-a")).thenReturn(List.of(rule));
    lenient().when(ruleRepository.findAll()).thenReturn(List.of(rule));
  }

  private RuleResponse editCalendarBand(long windowSeconds, String algorithm) {
    return updateBands(new RateBandRequest(windowSeconds, 2000L, "daily", algorithm));
  }

  private RuleResponse updateBands(RateBandRequest... bands) {
    return new RuleService(ruleRepository, repository)
        .updateRule(
            "set-a",
            "daily-rule",
            new UpdateRuleRequest(
                "Daily",
                true,
                "PER_IP",
                "ip",
                "REJECT_REQUEST",
                List.of(bands),
                null,
                null,
                null,
                1L),
            null);
  }

  private RateLimitRule saved() {
    ArgumentCaptor<RateLimitRule> saved = ArgumentCaptor.forClass(RateLimitRule.class);
    verify(ruleRepository).save(saved.capture());
    return saved.getValue();
  }

  @ParameterizedTest
  @CsvSource({"86400,TOKEN_BUCKET", "86400,SLIDING_WINDOW", "3600,"})
  @DisplayName("should refuse a calendar quota change without saving when no Mongo store is used")
  void refusesCalendarQuotaChangeWithoutSaving(long windowSeconds, String algorithm) {
    storeCalendarRule();

    assertThatThrownBy(() -> editCalendarBand(windowSeconds, algorithm))
        .isInstanceOf(InvalidRuleException.class)
        .hasMessageContaining("calendar quota");
    verify(ruleRepository, never()).save(any());
  }

  @Test
  @DisplayName("should keep the calendar quota of a capacity edit when no Mongo store is used")
  void keepsCalendarQuotaOnCapacityEdit() {
    storeCalendarRule();

    RuleResponse response = editCalendarBand(86400, null);

    ArgumentCaptor<RateLimitRule> saved = ArgumentCaptor.forClass(RateLimitRule.class);
    verify(ruleRepository).save(saved.capture());
    RateLimitBand band = saved.getValue().getBands().getFirst();
    assertThat(band.getAlgorithm()).isEqualTo(RateLimitAlgorithm.FIXED_WINDOW);
    assertThat(band.getQuotaPeriod()).isEqualTo(QuotaPeriod.DAILY);
    assertThat(band.getCapacity()).isEqualTo(2000L);
    assertThat(response.bands().getFirst().quotaPeriod()).isEqualTo("DAILY");
  }

  static Stream<Arguments> droppedCalendarBands() {
    return Stream.of(
        Arguments.of("daily", new RateBandRequest(86400L, 1000L, "day", "FIXED_WINDOW")),
        Arguments.of(null, new RateBandRequest(3600L, 1000L, "", "FIXED_WINDOW")),
        Arguments.of("daily", new RateBandRequest(60L, 30L, "per-minute", "SLIDING_WINDOW")));
  }

  @ParameterizedTest
  @MethodSource("droppedCalendarBands")
  @DisplayName("should refuse a rename, window change or removal that drops a calendar quota band")
  void refusesDroppingCalendarBandWithoutSaving(String storedLabel, RateBandRequest band) {
    storeCalendarRule(storedLabel);

    assertThatThrownBy(() -> updateBands(band))
        .isInstanceOf(InvalidRuleException.class)
        .hasMessageContaining("cannot remove or rename the calendar quota band");
    verify(ruleRepository, never()).save(any());
  }

  @ParameterizedTest
  @CsvSource(
      value = {"daily,daily", "NULL,''"},
      nullValues = "NULL")
  @DisplayName("should keep an untouched calendar quota band when the console edits another band")
  void keepsUntouchedCalendarBandOnConsoleEdit(String storedLabel, String sentLabel) {
    storeCalendarRule(
        storedLabel,
        RateLimitBand.builder(Duration.ofSeconds(60), 30)
            .label("per-minute")
            .algorithm(RateLimitAlgorithm.SLIDING_WINDOW)
            .build());

    updateBands(
        new RateBandRequest(86400L, 1000L, sentLabel, "FIXED_WINDOW"),
        new RateBandRequest(60L, 45L, "per-minute", "SLIDING_WINDOW"));

    List<RateLimitBand> bands = saved().getBands();
    assertThat(bands.get(0).getQuotaPeriod()).isEqualTo(QuotaPeriod.DAILY);
    assertThat(bands.get(1).getCapacity()).isEqualTo(45L);
  }

  @Test
  @DisplayName("should import an export over a stored calendar quota band and keep its period")
  void importsExportOverCalendarBand() {
    storeCalendarRule("daily");

    new RuleService(ruleRepository, repository)
        .importRules(
            List.of(
                new CreateRuleRequest(
                    "daily-rule",
                    "Daily",
                    true,
                    "PER_IP",
                    "ip",
                    "REJECT_REQUEST",
                    List.of(new RateBandRequest(86400L, 1000L, "daily", "FIXED_WINDOW")),
                    "set-a",
                    null,
                    null)));

    assertThat(saved().getBands().getFirst().getQuotaPeriod()).isEqualTo(QuotaPeriod.DAILY);
  }
}
