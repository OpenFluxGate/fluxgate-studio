package org.fluxgate.studio.admin.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fluxgate.control.aop.RuleChangeAspect;
import org.fluxgate.control.notify.RuleChangeNotifier;
import org.fluxgate.core.config.RateLimitRule;
import org.fluxgate.core.spi.RateLimitRuleRepository;
import org.fluxgate.studio.admin.dto.request.CreateRuleRequest;
import org.fluxgate.studio.admin.dto.request.RateBandRequest;
import org.fluxgate.studio.admin.dto.request.UpdateRuleRequest;
import org.fluxgate.studio.admin.exception.RuleVersionMismatchException;
import org.fluxgate.studio.admin.repository.DelegatingStudioRuleRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

/**
 * Which rule sets a write announces.
 *
 * <p>A service deletes the counters of every rule set it is told about. Announcing more than the
 * rule set that changed gives every caller of the other rule sets a fresh quota.
 */
@DisplayName("Rule change notifications")
class RuleChangeNotificationTest {

  private final RuleChangeNotifier notifier = mock(RuleChangeNotifier.class);
  private final RuleChangeAspect aspect = new RuleChangeAspect(notifier);
  private RuleService service;

  @BeforeEach
  void setUp() {
    StoredRules rules = new StoredRules();
    AspectJProxyFactory factory =
        new AspectJProxyFactory(new RuleService(rules, new DelegatingStudioRuleRepository(rules)));
    factory.addAspect(aspect);
    service = factory.getProxy();
  }

  @AfterEach
  void tearDown() {
    aspect.shutdown();
  }

  @Test
  @DisplayName("a write to one rule announces the rule set of that rule only")
  void aWriteToOneRuleAnnouncesItsRuleSet() {
    service.createRule(rule("login", "login-ip"));
    service.updateRule("login", "login-ip", edit(1L), null);
    service.toggleRule("login", "login-ip", null);
    service.deleteRule("login", "login-ip");

    verify(notifier, times(4)).publishChange("login");
    verifyNoMoreInteractions(notifier);
  }

  @Test
  @DisplayName("a write that names no rule set announces the one the rule is stored in")
  void aWriteWithoutRuleSetAnnouncesTheStoredOne() {
    service.createRule(rule("login", "login-ip"));
    service.updateRule("login-ip", edit(1L), null);
    service.toggleRule("login-ip", null);
    service.deleteRule("login-ip");

    verify(notifier, times(4)).publishChange("login");
    verifyNoMoreInteractions(notifier);
  }

  @Test
  @DisplayName("an import announces every rule set")
  void anImportAnnouncesEveryRuleSet() {
    service.importRules(List.of(rule("login", "login-ip"), rule("plan", "plan-month")));

    verify(notifier).publishFullReload();
    verifyNoMoreInteractions(notifier);
  }

  @Test
  @DisplayName("a refused write announces nothing")
  void aRefusedWriteAnnouncesNothing() {
    service.createRule(rule("login", "login-ip"));

    assertThatThrownBy(() -> service.updateRule("login", "login-ip", edit(7L), null))
        .isInstanceOf(RuleVersionMismatchException.class);

    verify(notifier).publishChange(any());
    verifyNoMoreInteractions(notifier);
  }

  private static CreateRuleRequest rule(String ruleSetId, String id) {
    return new CreateRuleRequest(
        id,
        id,
        true,
        "PER_USER",
        "userId",
        "REJECT_REQUEST",
        List.of(new RateBandRequest(60L, 10L, "minute")),
        ruleSetId,
        null,
        null);
  }

  private static UpdateRuleRequest edit(Long version) {
    return new UpdateRuleRequest(
        "renamed",
        true,
        "PER_USER",
        "userId",
        "REJECT_REQUEST",
        List.of(new RateBandRequest(60L, 5L, "minute")),
        null,
        null,
        null,
        version);
  }

  /** The rule store of the engine, reduced to a map. */
  private static final class StoredRules implements RateLimitRuleRepository {

    private final Map<String, RateLimitRule> rules = new LinkedHashMap<>();

    @Override
    public List<RateLimitRule> findByRuleSetId(String ruleSetId) {
      return rules.values().stream()
          .filter(rule -> ruleSetId.equals(rule.getRuleSetIdOrNull()))
          .toList();
    }

    @Override
    public Optional<RateLimitRule> findById(String id) {
      return Optional.ofNullable(rules.get(id));
    }

    @Override
    public void save(RateLimitRule rule) {
      rules.put(rule.getId(), rule);
    }

    @Override
    public boolean deleteById(String id) {
      return rules.remove(id) != null;
    }

    @Override
    public List<RateLimitRule> findAll() {
      return List.copyOf(rules.values());
    }

    @Override
    public int deleteByRuleSetId(String ruleSetId) {
      List<RateLimitRule> found = findByRuleSetId(ruleSetId);
      found.forEach(rule -> rules.remove(rule.getId()));
      return found.size();
    }
  }
}
