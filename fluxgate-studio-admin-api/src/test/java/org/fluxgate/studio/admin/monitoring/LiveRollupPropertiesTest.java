package org.fluxgate.studio.admin.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class LiveRollupPropertiesTest {
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(PropertiesOnly.class);

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(LiveRollupProperties.class)
  static class PropertiesOnly {}

  @Test
  void rejectsAnEqualDevelopmentSecretInProd() {
    runner
        .withPropertyValues(
            "spring.profiles.active=prod",
            "fluxgate.studio.live.fingerprint-secret="
                + new String(LiveRollupProperties.DEVELOPMENT_SECRET))
        .run(
            context -> {
              assertThat(context).hasFailed();
              assertThat(context.getStartupFailure())
                  .hasRootCauseMessage(
                      "The development STUDIO_LIVE_FINGERPRINT_SECRET is allowed only with the active dev profile");
            });
  }

  @Test
  void acceptsAPrivateSecretInProd() {
    runner
        .withPropertyValues(
            "spring.profiles.active=prod",
            "fluxgate.studio.live.fingerprint-secret=" + LivePrivacyTest.SECRET)
        .run(context -> assertThat(context).hasNotFailed());
  }

  @Test
  void acceptsTheDevelopmentDefaultInDev() {
    runner
        .withPropertyValues(
            "spring.profiles.active=dev",
            "fluxgate.studio.live.fingerprint-secret=" + LiveRollupProperties.DEVELOPMENT_SECRET)
        .run(context -> assertThat(context).hasNotFailed());
  }

  @Test
  void acceptsTheDefaultWhenDevIsOneOfTheActiveProfiles() {
    runner
        .withPropertyValues(
            "spring.profiles.active=local,dev",
            "fluxgate.studio.live.fingerprint-secret=" + LiveRollupProperties.DEVELOPMENT_SECRET)
        .run(context -> assertThat(context).hasNotFailed());
  }

  @Test
  void rejectsTheDevelopmentDefaultWithoutAnActiveProfile() {
    runner
        .withPropertyValues(
            "fluxgate.studio.live.fingerprint-secret=" + LiveRollupProperties.DEVELOPMENT_SECRET)
        .run(context -> assertThat(context).hasFailed());
  }
}
