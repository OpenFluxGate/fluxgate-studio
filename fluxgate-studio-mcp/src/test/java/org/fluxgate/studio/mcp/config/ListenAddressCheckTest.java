package org.fluxgate.studio.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** An empty variable must not open the server to every machine around it. */
class ListenAddressCheckTest {

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(ServerProperties.class)
  @Import(ListenAddressCheck.class)
  static class OnlyTheCheck {}

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(OnlyTheCheck.class);

  @Test
  void theDefaultsOfTheSettingsFilePass() {
    runner.run(context -> assertThat(context).hasNotFailed());
  }

  @ParameterizedTest
  @CsvSource({"server.address, SERVER_ADDRESS", "server.port, SERVER_PORT"})
  void anEmptyValueStopsTheStartAndTheReportNamesTheVariable(String property, String variable) {
    runner
        .withPropertyValues(property + "=")
        .run(
            context ->
                assertThat(context.getStartupFailure())
                    .rootCause()
                    .isInstanceOfSatisfying(
                        InvalidConfigurationPropertyValueException.class,
                        failure -> {
                          assertThat(failure.getName()).isEqualTo(property);
                          assertThat(failure.getReason()).contains(variable, "must not be empty");
                        }));
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 65536, 70000})
  void aPortThatDoesNotExistStopsTheStartAndTheReportNamesTheVariable(int port) {
    runner
        .withPropertyValues("server.port=" + port)
        .run(
            context ->
                assertThat(context.getStartupFailure())
                    .rootCause()
                    .isInstanceOfSatisfying(
                        InvalidConfigurationPropertyValueException.class,
                        failure -> {
                          assertThat(failure.getName()).isEqualTo("server.port");
                          assertThat(failure.getValue()).isEqualTo(port);
                          assertThat(failure.getReason()).contains("SERVER_PORT", "65535");
                        }));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 65535})
  void theLowestAndTheHighestPortPass(int port) {
    runner
        .withPropertyValues("server.port=" + port)
        .run(context -> assertThat(context).hasNotFailed());
  }
}
