package org.fluxgate.studio.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.fluxgate.core.config.LimitScope;
import org.fluxgate.core.config.OnLimitExceedPolicy;
import org.fluxgate.core.config.RateLimitAlgorithm;
import org.fluxgate.core.config.RateLimitBand;
import org.fluxgate.core.config.RateLimitRule;
import org.fluxgate.core.spi.RateLimitRuleRepository;
import org.fluxgate.studio.admin.dto.request.CreateRuleRequest;
import org.fluxgate.studio.admin.dto.request.RateBandRequest;
import org.fluxgate.studio.admin.dto.request.UpdateRuleRequest;
import org.fluxgate.studio.admin.dto.response.RuleProblem;
import org.fluxgate.studio.admin.exception.InvalidRuleException;
import org.fluxgate.studio.admin.repository.RuleVersions;
import org.fluxgate.studio.admin.repository.StudioRuleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Limits that services with Redis cannot count. The numbers were seen with real services. */
@ExtendWith(MockitoExtension.class)
class RuleServiceRedisLimitTest {

  private static final String SET = "login-api";
  private static final long DAY = 86_400L;

  @Mock private RateLimitRuleRepository ruleRepository;
  @Mock private StudioRuleRepository store;

  private RuleService service;

  @BeforeEach
  void setUp() {
    lenient()
        .when(store.normalizeRuleSetId(any()))
        .thenAnswer(invocation -> invocation.getArgument(0));
    lenient().when(store.insertIfAbsent(any())).thenReturn(true);
    lenient().when(store.replaceIfVersionMatches(any(), anyLong())).thenReturn(true);
    service = new RuleService(ruleRepository, store);
  }

  private static CreateRuleRequest create(String id, boolean enabled, RateBandRequest... bands) {
    return new CreateRuleRequest(
        id, id, enabled, "PER_IP", "ip", "REJECT_REQUEST", List.of(bands), SET, null, null);
  }

  private static RateBandRequest limit(long seconds, long capacity, String algorithm) {
    return new RateBandRequest(seconds, capacity, "", algorithm);
  }

  private RateLimitRule stored(boolean enabled, long capacity) {
    RateLimitRule rule =
        RateLimitRule.builder("big")
            .name("big")
            .enabled(enabled)
            .scope(LimitScope.PER_IP)
            .keyStrategyId("ip")
            .onLimitExceedPolicy(OnLimitExceedPolicy.REJECT_REQUEST)
            .ruleSetId(SET)
            .attribute(RuleVersions.VERSION_ATTRIBUTE, 1L)
            .addBand(
                RateLimitBand.builder(Duration.ofSeconds(DAY), capacity)
                    .label("")
                    .algorithm(RateLimitAlgorithm.TOKEN_BUCKET)
                    .build())
            .build();
    lenient().when(store.findById(SET, "big")).thenReturn(Optional.of(rule));
    return rule;
  }

  private static UpdateRuleRequest update(boolean enabled, RateBandRequest band) {
    return new UpdateRuleRequest(
        "New name", enabled, "PER_IP", "ip", "REJECT_REQUEST", List.of(band), SET, null, null, 1L);
  }

  private static void assertRefused(ThrowingCallable save, String field) {
    assertRefused(save, field, "for a larger limit");
  }

  private static void assertRefused(ThrowingCallable save, String field, String words) {
    assertThatThrownBy(save)
        .isInstanceOfSatisfying(
            InvalidRuleException.class,
            refusal -> {
              assertThat(refusal.getCode()).isEqualTo("TOKEN_BUCKET_TOO_LARGE");
              assertThat(refusal.getField()).isEqualTo(field);
              assertThat(refusal.getReason()).contains(words);
            });
  }

  @ParameterizedTest
  @CsvSource({
    "1, 9007199254",
    "60, 150119987",
    "3600, 2501999",
    "86400, 104249",
    "604800, 14892",
    "2592000, 3474"
  })
  void takesTheLargestTokenBucketAndNoLargerOne(long seconds, long largest) {
    assertThat(service.createRule(create("fits", true, limit(seconds, largest, null))).problems())
        .isEmpty();

    assertRefused(
        () -> service.createRule(create("big", true, limit(seconds, largest + 1, null))),
        "bands[0].capacity",
        "at most " + largest + " requests per " + seconds + " seconds");
  }

  @Test
  void adviceDependsOnTheWindow() {
    assertRefused(
        () -> service.createRule(create("week", true, limit(604_800L, 20_000L, null))),
        "bands[0].capacity",
        "use SLIDING_WINDOW or FIXED_WINDOW");
    assertRefused(
        () -> service.createRule(create("month", true, limit(2_592_000L, 10_000L, null))),
        "bands[0].capacity",
        "use FIXED_WINDOW");
  }

  @ParameterizedTest
  @ValueSource(strings = {"SLIDING_WINDOW", "FIXED_WINDOW"})
  void otherAlgorithmsHaveNoBound(String algorithm) {
    service.createRule(create("large", true, limit(DAY, 1_000_000L, algorithm)));

    verify(store).insertIfAbsent(any());
  }

  @Test
  void namesTheLimitThatIsTooLarge() {
    assertRefused(
        () ->
            service.createRule(
                create("two", true, limit(60L, 10L, null), limit(DAY, 200_000L, null))),
        "bands[1].capacity");
    verify(store, never()).insertIfAbsent(any());
  }

  @Test
  void ruleThatIsOffKeepsAnyLimit() {
    service.createRule(create("off", false, limit(DAY, 200_000L, null)));

    verify(store).insertIfAbsent(any());
  }

  @Test
  void editOfARuleThatIsOnIsRefusedEvenWhenOnlyTheNameChanges() {
    stored(true, 200_000L);

    assertRefused(
        () ->
            service.updateRule(
                SET, "big", update(true, limit(DAY, 200_000L, "TOKEN_BUCKET")), null),
        "bands[0].capacity");
    verify(store, never()).replaceIfVersionMatches(any(), anyLong());
  }

  @Test
  void editMaySwitchOffOrChooseAnotherAlgorithm() {
    stored(true, 200_000L);

    service.updateRule(SET, "big", update(false, limit(DAY, 200_000L, "TOKEN_BUCKET")), null);
    service.updateRule(SET, "big", update(true, limit(DAY, 200_000L, "FIXED_WINDOW")), null);
  }

  @Test
  void switchingOffAlwaysWorksAndSwitchingOnIsRefused() {
    stored(true, 200_000L);
    assertThat(service.toggleRule(SET, "big", null).enabled()).isFalse();

    stored(false, 200_000L);
    assertRefused(() -> service.toggleRule(SET, "big", null), "bands[0].capacity");
  }

  @Test
  void importNamesTheRuleAndWritesNothing() {
    assertRefused(
        () ->
            service.importRules(
                List.of(
                    create("fits", true, limit(DAY, 100_000L, null)),
                    create("off", false, limit(DAY, 200_000L, null)),
                    create("big", true, limit(DAY, 200_000L, null)))),
        "rules[2].bands[0].capacity",
        "rule big: ");
    verify(store, never()).insertIfAbsent(any());
  }

  @Test
  void ruleThatStopsServicesIsReportedOnlyWhileItIsOn() {
    List<RateLimitRule> rules =
        List.of(stored(true, 200_000L), stored(false, 200_000L), stored(true, 10L));
    when(store.findPage(SET, 0, Integer.MAX_VALUE)).thenReturn(rules);

    assertThat(service.getRulesByRuleSetId(SET))
        .extracting(rule -> rule.problems())
        .containsExactly(List.of(RuleProblem.TOKEN_BUCKET_TOO_LARGE), List.of(), List.of());
  }

  @Test
  void installationWithoutRedisCanSwitchTheCheckOff() {
    RuleService unchecked = new RuleService(ruleRepository, store, false);
    stored(false, 200_000L);

    unchecked.createRule(create("large", true, limit(DAY, 1_000_000L, null)));

    assertThat(unchecked.toggleRule(SET, "big", null).enabled()).isTrue();
    assertThat(unchecked.toggleRule(SET, "big", null).problems()).isEmpty();
  }
}
