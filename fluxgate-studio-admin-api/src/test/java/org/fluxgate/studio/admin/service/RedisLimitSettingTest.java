package org.fluxgate.studio.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.fluxgate.core.spi.RateLimitRuleRepository;
import org.fluxgate.studio.admin.repository.StudioRuleRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Reads the shipped settings file, where the name of the variable and its default stand. */
class RedisLimitSettingTest {

  @ParameterizedTest(name = "{0}")
  @CsvSource({"unrelated=1,true", "STUDIO_CHECK_REDIS_LIMITS=false,false"})
  void checkIsOnUntilTheDocumentedVariableTurnsItOff(String variable, boolean on) {
    new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withBean(RateLimitRuleRepository.class, () -> mock(RateLimitRuleRepository.class))
        .withBean(StudioRuleRepository.class, () -> mock(StudioRuleRepository.class))
        .withBean(RuleService.class)
        .withPropertyValues(variable)
        .run(
            context ->
                assertThat(context.getBean(RuleService.class))
                    .extracting("checkRedisLimits")
                    .isEqualTo(on));
  }
}
