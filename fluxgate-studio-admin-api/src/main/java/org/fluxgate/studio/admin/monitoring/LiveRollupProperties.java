package org.fluxgate.studio.admin.monitoring;

import java.util.Arrays;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;

@ConfigurationProperties(prefix = "fluxgate.studio.live")
public record LiveRollupProperties(
    @DefaultValue("true") boolean enabled, @DefaultValue("") String fingerprintSecret)
    implements EnvironmentAware {
  public static final String DEVELOPMENT_SECRET = "local-development-only-live-fingerprint-secret";

  public LiveRollupProperties {
    if (enabled && (fingerprintSecret == null || fingerprintSecret.length() < 32)) {
      throw new IllegalArgumentException(
          "Live rollups require STUDIO_LIVE_FINGERPRINT_SECRET with at least 32 characters");
    }
  }

  @Override
  public void setEnvironment(Environment environment) {
    if (DEVELOPMENT_SECRET.equals(fingerprintSecret)
        && Arrays.stream(environment.getActiveProfiles()).noneMatch("dev"::equals)) {
      throw new IllegalArgumentException(
          "The development STUDIO_LIVE_FINGERPRINT_SECRET is allowed only with the active dev profile");
    }
  }
}
