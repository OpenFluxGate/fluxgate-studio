package org.fluxgate.studio.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;

/**
 * The settings as the application file maps them. Every test starts a small context that reads the
 * real application file, with environment names given the way a deployment gives them.
 */
class StudioMcpPropertiesTest {

  private static final String SECRET = "unit-test-secret-value-0123456789";

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(StudioMcpProperties.class)
  static class PropertiesOnly {}

  private static ApplicationContextRunner runner(String... pairs) {
    return new ApplicationContextRunner()
        .withInitializer(
            context ->
                context
                    .getEnvironment()
                    .getPropertySources()
                    .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME))
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(PropertiesOnly.class)
        .withPropertyValues(pairs);
  }

  /** The pairs of the framework lose what is blank around a value, a map keeps it. */
  private static ApplicationContextRunner runnerWithSecret(String secret) {
    return runner()
        .withInitializer(
            context ->
                TestPropertyValues.of(Map.of("STUDIO_MCP_CLIENT_SECRET", secret)).applyTo(context));
  }

  private static Throwable rootCause(Throwable failure) {
    Throwable current = failure;
    while (current.getCause() != null && current.getCause() != current) {
      current = current.getCause();
    }
    return current;
  }

  private static String allMessages(Throwable failure) {
    StringBuilder text = new StringBuilder();
    for (Throwable current = failure; current != null; current = current.getCause()) {
      text.append(current.getMessage()).append('\n');
      if (current.getCause() == current) {
        break;
      }
    }
    return text.toString();
  }

  /** The property values that the failure report of Spring Boot would print for a failure. */
  private static String reportedValues(Throwable failure) {
    StringBuilder text = new StringBuilder();
    for (Throwable current = failure; current != null; current = current.getCause()) {
      if (current instanceof BindException bind && bind.getProperty() != null) {
        text.append(bind.getProperty().getValue()).append('\n');
      }
      if (current.getCause() == current) {
        break;
      }
    }
    return text.toString();
  }

  @Test
  void theDefaultsAreTheDocumentedOnes() {
    runner("STUDIO_MCP_CLIENT_SECRET=" + SECRET)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              StudioMcpProperties properties = context.getBean(StudioMcpProperties.class);
              assertThat(properties.publicUrl()).isEqualTo("http://localhost:8091/mcp");
              assertThat(properties.resourceMetadataUrl())
                  .isEqualTo("http://localhost:8091/.well-known/oauth-protected-resource/mcp");
              assertThat(properties.issuerUri())
                  .isEqualTo("http://keycloak.localhost:8080/realms/fluxgate");
              assertThat(properties.jwkSetUri())
                  .isEqualTo(
                      "http://keycloak.localhost:8080/realms/fluxgate/protocol/openid-connect/certs");
              assertThat(properties.requiredScope()).isEqualTo("studio.read");
              assertThat(properties.clockSkew()).isEqualTo(Duration.ofSeconds(10));

              StudioMcpProperties.Exchange exchange = properties.exchange();
              assertThat(exchange.tokenEndpoint())
                  .isEqualTo(
                      "http://keycloak.localhost:8080/realms/fluxgate/protocol/openid-connect/token");
              assertThat(exchange.clientId()).isEqualTo("fluxgate-studio-mcp");
              assertThat(exchange.clientSecret()).isEqualTo(SECRET);
              assertThat(exchange.audience()).isEqualTo("fluxgate-studio-admin-api");
              assertThat(exchange.allowedRoles()).containsExactly("user");
              assertThat(exchange.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
              assertThat(exchange.readTimeout()).isEqualTo(Duration.ofSeconds(3));
              assertThat(exchange.cacheMax()).isEqualTo(Duration.ofSeconds(30));

              StudioMcpProperties.AdminApi adminApi = properties.adminApi();
              assertThat(adminApi.baseUrl()).isEqualTo("http://localhost:8090");
              assertThat(adminApi.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
              assertThat(adminApi.timeout()).isEqualTo(Duration.ofSeconds(8));
              assertThat(adminApi.maxResponseBytes()).isEqualTo(8_388_608);

              assertThat(properties.changes().prepared()).isFalse();
              assertThat(properties.changes().checkRedisLimits()).isTrue();
              assertThat(properties.limits().callsPerMinute()).isEqualTo(30);
              assertThat(properties.limits().maxResultBytes()).isEqualTo(32_768);
              assertThat(properties.limits().maxRequestBytes()).isEqualTo(262_144);
              assertThat(properties.allowedOrigins()).isEmpty();
              assertThat(properties.allowedHosts()).isEmpty();
              assertThat(properties.legacyClients().enabled()).isTrue();

              assertThat(context.getEnvironment().getProperty("server.address"))
                  .isEqualTo("127.0.0.1");
              assertThat(context.getEnvironment().getProperty("server.port")).isEqualTo("8091");
              assertThat(
                      context
                          .getEnvironment()
                          .getProperty("spring.ai.mcp.server.modern.max-request-size"))
                  .isEqualTo("262144");
              assertThat(context.getEnvironment().getProperty("spring.ai.mcp.server.protocol"))
                  .isEqualTo("MODERN");
              assertThat(context.getEnvironment().getProperty("server.forward-headers-strategy"))
                  .isEqualTo("none");
              assertThat(
                      context
                          .getEnvironment()
                          .getProperty("management.endpoints.web.exposure.include"))
                  .isEqualTo("health");
            });
  }

  @Test
  void everyEnvironmentNameOfTheTableReachesItsProperty() {
    runner(
            "STUDIO_MCP_CLIENT_SECRET=" + SECRET,
            "SERVER_ADDRESS=0.0.0.0",
            "SERVER_PORT=18091",
            "STUDIO_MCP_PUBLIC_URL=https://mcp.example.com/studio/mcp",
            "STUDIO_MCP_RESOURCE_METADATA_URL=https://meta.example.com/doc",
            "KEYCLOAK_ISSUER_URI=https://sso.example.com/realms/prod",
            "KEYCLOAK_JWK_SET_URI=http://keycloak.internal:8080/realms/prod/certs",
            "STUDIO_MCP_REQUIRED_SCOPE=studio.other",
            "STUDIO_MCP_CLOCK_SKEW=30",
            "STUDIO_MCP_TOKEN_ENDPOINT=http://keycloak.internal:8080/realms/prod/token",
            "STUDIO_MCP_CLIENT_ID=other-client",
            "STUDIO_MCP_UPSTREAM_AUDIENCE=other-api",
            "STUDIO_MCP_UPSTREAM_ALLOWED_ROLES=user, viewer",
            "STUDIO_MCP_EXCHANGE_CONNECT_TIMEOUT=1s",
            "STUDIO_MCP_EXCHANGE_READ_TIMEOUT=1500ms",
            "STUDIO_MCP_TOKEN_CACHE_SECONDS=120",
            "STUDIO_ADMIN_API_URL=http://admin-api:8090/prefix//",
            "STUDIO_MCP_UPSTREAM_CONNECT_TIMEOUT=3",
            "STUDIO_MCP_UPSTREAM_TIMEOUT=5s",
            "STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES=1000",
            "STUDIO_CONSOLE_URL=https://studio.example.com:8443/",
            "STUDIO_CHECK_REDIS_LIMITS=false",
            "STUDIO_MCP_CALLS_PER_MINUTE=7",
            "STUDIO_MCP_MAX_RESULT_BYTES=2000",
            "STUDIO_MCP_MAX_REQUEST_BYTES=3000",
            "STUDIO_MCP_ALLOWED_ORIGINS=https://studio.example.com, http://localhost:3000",
            "STUDIO_MCP_ALLOWED_HOSTS=mcp.example.com,mcp.example.com:8091",
            "STUDIO_MCP_LEGACY_CLIENTS=false")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              StudioMcpProperties properties = context.getBean(StudioMcpProperties.class);
              assertThat(properties.publicUrl()).isEqualTo("https://mcp.example.com/studio/mcp");
              assertThat(properties.resourceMetadataUrl())
                  .isEqualTo("https://meta.example.com/doc");
              assertThat(properties.issuerUri()).isEqualTo("https://sso.example.com/realms/prod");
              assertThat(properties.jwkSetUri())
                  .isEqualTo("http://keycloak.internal:8080/realms/prod/certs");
              assertThat(properties.requiredScope()).isEqualTo("studio.other");
              assertThat(properties.clockSkew()).isEqualTo(Duration.ofSeconds(30));
              StudioMcpProperties.Exchange exchange = properties.exchange();
              assertThat(exchange.tokenEndpoint())
                  .isEqualTo("http://keycloak.internal:8080/realms/prod/token");
              assertThat(exchange.clientId()).isEqualTo("other-client");
              assertThat(exchange.audience()).isEqualTo("other-api");
              assertThat(exchange.allowedRoles()).containsExactly("user", "viewer");
              assertThat(exchange.allowsRole("VIEWER")).isTrue();
              assertThat(exchange.allowsRole("admin")).isFalse();
              assertThat(exchange.allowsRole(null)).isFalse();
              assertThat(exchange.connectTimeout()).isEqualTo(Duration.ofSeconds(1));
              assertThat(exchange.readTimeout()).isEqualTo(Duration.ofMillis(1500));
              assertThat(exchange.cacheMax()).isEqualTo(Duration.ofSeconds(120));
              assertThat(properties.adminApi().baseUrl()).isEqualTo("http://admin-api:8090/prefix");
              assertThat(properties.adminApi().connectTimeout()).isEqualTo(Duration.ofSeconds(3));
              assertThat(properties.adminApi().timeout()).isEqualTo(Duration.ofSeconds(5));
              assertThat(properties.adminApi().maxResponseBytes()).isEqualTo(1000);
              assertThat(properties.changes().prepared()).isTrue();
              assertThat(properties.changes().consoleUrl())
                  .isEqualTo("https://studio.example.com:8443");
              assertThat(properties.changes().checkRedisLimits()).isFalse();
              assertThat(properties.limits().callsPerMinute()).isEqualTo(7);
              assertThat(properties.limits().maxResultBytes()).isEqualTo(2000);
              assertThat(properties.limits().maxRequestBytes()).isEqualTo(3000);
              assertThat(properties.allowedOrigins())
                  .containsExactly("https://studio.example.com", "http://localhost:3000");
              assertThat(properties.allowedHosts())
                  .containsExactly("mcp.example.com", "mcp.example.com:8091");
              assertThat(properties.legacyClients().enabled()).isFalse();
              assertThat(context.getEnvironment().getProperty("server.address"))
                  .isEqualTo("0.0.0.0");
              assertThat(context.getEnvironment().getProperty("server.port")).isEqualTo("18091");
              assertThat(
                      context
                          .getEnvironment()
                          .getProperty("spring.ai.mcp.server.modern.max-request-size"))
                  .isEqualTo("3000");
            });
  }

  @Test
  void theMetadataAddressIsDerivedFromThePublicAddress() {
    Map<String, String> expected = new LinkedHashMap<>();
    expected.put(
        "https://mcp.example.com/mcp",
        "https://mcp.example.com/.well-known/oauth-protected-resource/mcp");
    expected.put(
        "https://mcp.example.com:8443/studio/mcp",
        "https://mcp.example.com:8443/.well-known/oauth-protected-resource/studio/mcp");
    expected.put(
        "https://mcp.example.com", "https://mcp.example.com/.well-known/oauth-protected-resource");
    expected.put(
        "https://mcp.example.com/", "https://mcp.example.com/.well-known/oauth-protected-resource");
    expected.forEach(
        (publicUrl, metadataUrl) ->
            runner("STUDIO_MCP_CLIENT_SECRET=" + SECRET, "STUDIO_MCP_PUBLIC_URL=" + publicUrl)
                .run(
                    context ->
                        assertThat(context.getBean(StudioMcpProperties.class).resourceMetadataUrl())
                            .isEqualTo(metadataUrl)));
  }

  @Test
  void theApplicationDoesNotStartWithoutTheClientSecret() {
    runner()
        .run(
            context -> {
              assertThat(context).hasFailed();
              Throwable cause = rootCause(context.getStartupFailure());
              assertThat(cause).isInstanceOf(IllegalArgumentException.class);
              assertThat(cause.getMessage())
                  .isEqualTo(
                      "fluxgate.studio.mcp.exchange.client-secret (environment variable"
                          + " STUDIO_MCP_CLIENT_SECRET) is required");
            });
  }

  @Test
  void aWrongValueStopsTheStartAndTheMessageNamesThePropertyAndNeverAValue() {
    Map<String, String> wrong = new LinkedHashMap<>();
    wrong.put("STUDIO_MCP_PUBLIC_URL=mcp.example.com/mcp", "public-url");
    wrong.put("STUDIO_MCP_PUBLIC_URL=ftp://mcp.example.com/mcp", "public-url");
    wrong.put("STUDIO_MCP_PUBLIC_URL=https://mcp.example.com/mcp?x=1", "public-url");
    wrong.put("STUDIO_MCP_PUBLIC_URL=https://mcp.example.com/mcp#part", "public-url");
    wrong.put("STUDIO_MCP_PUBLIC_URL=https://user:pw@mcp.example.com/mcp", "public-url");
    wrong.put("STUDIO_MCP_PUBLIC_URL=https://mcp example.com/mcp", "public-url");
    wrong.put("STUDIO_MCP_PUBLIC_URL=https:///mcp", "public-url");
    wrong.put("STUDIO_MCP_RESOURCE_METADATA_URL=not-a-url", "resource-metadata-url");
    wrong.put("KEYCLOAK_ISSUER_URI=zzz-wrong-value", "issuer-uri");
    wrong.put("KEYCLOAK_JWK_SET_URI=zzz-wrong-value/certs", "jwk-set-uri");
    wrong.put("STUDIO_MCP_REQUIRED_SCOPE=two scopes", "required-scope");
    wrong.put("STUDIO_MCP_REQUIRED_SCOPE=quote\"inside", "required-scope");
    wrong.put("STUDIO_MCP_CLOCK_SKEW=-1s", "clock-skew");
    wrong.put("STUDIO_MCP_CLOCK_SKEW=301s", "clock-skew");
    wrong.put("STUDIO_MCP_TOKEN_ENDPOINT=zzz-wrong-value", "exchange.token-endpoint");
    wrong.put("STUDIO_MCP_CLIENT_ID= ", "exchange.client-id");
    wrong.put("STUDIO_MCP_CLIENT_SECRET=zzz\nwrong", "exchange.client-secret");
    wrong.put("STUDIO_MCP_CLIENT_SECRET=zzz\twrong", "exchange.client-secret");
    wrong.put("STUDIO_MCP_UPSTREAM_AUDIENCE= ", "exchange.audience");
    wrong.put("STUDIO_MCP_UPSTREAM_ALLOWED_ROLES=", "exchange.allowed-roles");
    wrong.put("STUDIO_MCP_EXCHANGE_CONNECT_TIMEOUT=0s", "exchange.connect-timeout");
    wrong.put("STUDIO_MCP_EXCHANGE_CONNECT_TIMEOUT=61", "exchange.connect-timeout");
    wrong.put("STUDIO_MCP_EXCHANGE_READ_TIMEOUT=-2s", "exchange.read-timeout");
    wrong.put("STUDIO_MCP_EXCHANGE_READ_TIMEOUT=3000", "exchange.read-timeout");
    wrong.put("STUDIO_MCP_TOKEN_CACHE_SECONDS=-1", "exchange.cache-max");
    wrong.put("STUDIO_MCP_TOKEN_CACHE_SECONDS=301", "exchange.cache-max");
    wrong.put("STUDIO_ADMIN_API_URL=zzz-wrong-value", "admin-api.base-url");
    wrong.put("STUDIO_ADMIN_API_URL=http://studio:65536", "admin-api.base-url");
    wrong.put("STUDIO_CONSOLE_URL=zzz-wrong-value", "changes.console-url");
    wrong.put("STUDIO_CONSOLE_URL=https://studio.example.com/rules", "changes.console-url");
    wrong.put("STUDIO_CONSOLE_URL=https://studio.example.com/?a=b", "changes.console-url");
    wrong.put("STUDIO_CONSOLE_URL=https://me@studio.example.com", "changes.console-url");
    wrong.put("STUDIO_CONSOLE_URL=http://studio_ui:3000", "changes.console-url");
    wrong.put("STUDIO_MCP_UPSTREAM_CONNECT_TIMEOUT=0", "admin-api.connect-timeout");
    wrong.put("STUDIO_MCP_UPSTREAM_CONNECT_TIMEOUT=60001ms", "admin-api.connect-timeout");
    wrong.put("STUDIO_MCP_UPSTREAM_TIMEOUT=0", "admin-api.timeout");
    wrong.put("STUDIO_MCP_UPSTREAM_TIMEOUT=8000", "admin-api.timeout");
    wrong.put("STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES=0", "admin-api.max-response-bytes");
    wrong.put("STUDIO_MCP_CALLS_PER_MINUTE=0", "limits.calls-per-minute");
    wrong.put("STUDIO_MCP_MAX_RESULT_BYTES=0", "limits.max-result-bytes");
    wrong.put("STUDIO_MCP_MAX_REQUEST_BYTES=-5", "limits.max-request-bytes");
    wrong.put("STUDIO_MCP_MAX_REQUEST_BYTES=1023", "limits.max-request-bytes");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=https://studio.example.com/path", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=https://studio.example.com:*", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=*", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=zzz.wrong.value", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=https://a.example.com?x=1", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=https://user@a.example.com", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=https://a.example.com/", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=https://a b.example.com", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=HTTPS://a.example.com", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=https://A.example.com", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=https://a.example.com:443", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=http://a.example.com:80", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=https://a.example.com:08443", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=https://a.example.com:", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=https://a.example.com:65536", "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_ORIGINS=ftp://a.example.com", "allowed-origins");
    wrong.put(
        "STUDIO_MCP_ALLOWED_ORIGINS=https://a.example.com,,https://b.example.com",
        "allowed-origins");
    wrong.put("STUDIO_MCP_ALLOWED_HOSTS=mcp.example.com/path", "allowed-hosts");
    wrong.put("STUDIO_MCP_ALLOWED_HOSTS=mcp.example.com:*", "allowed-hosts");

    List<String> problems = new ArrayList<>();
    wrong.forEach(
        (pair, property) ->
            runner(
                    "STUDIO_MCP_CLIENT_SECRET=" + SECRET,
                    "KEYCLOAK_JWK_SET_URI=http://keycloak:8080/certs",
                    "STUDIO_MCP_TOKEN_ENDPOINT=http://keycloak:8080/token",
                    pair)
                .run(
                    context -> {
                      if (context.getStartupFailure() == null) {
                        problems.add(pair + " was accepted");
                        return;
                      }
                      String variable = pair.substring(0, pair.indexOf('='));
                      String value = pair.substring(pair.indexOf('=') + 1);
                      String message = rootCause(context.getStartupFailure()).getMessage();
                      String prefix =
                          "fluxgate.studio.mcp."
                              + property
                              + " (environment variable "
                              + variable
                              + ") ";
                      if (message == null || !message.startsWith(prefix)) {
                        problems.add(pair + " gave another message, " + message);
                      } else if (value.length() > 3 && message.contains(value)) {
                        problems.add(pair + " shows the value");
                      }
                      if (allMessages(context.getStartupFailure()).contains(SECRET)) {
                        problems.add(pair + " shows the secret");
                      }
                      if (reportedValues(context.getStartupFailure()).contains(SECRET)) {
                        problems.add(pair + " would show the secret in the failure report");
                      }
                    }));
    assertThat(problems).isEmpty();
  }

  @Test
  void valuesAtTheirLimitsAndTheUsualFormsOfAnOriginAreAccepted() {
    runner(
            "STUDIO_MCP_CLIENT_SECRET=" + SECRET,
            "STUDIO_MCP_CLOCK_SKEW=5m",
            "STUDIO_MCP_MAX_REQUEST_BYTES=1024",
            "STUDIO_ADMIN_API_URL=http://studio:65535",
            "STUDIO_MCP_EXCHANGE_CONNECT_TIMEOUT=60",
            "STUDIO_MCP_EXCHANGE_READ_TIMEOUT=60s",
            "STUDIO_MCP_UPSTREAM_CONNECT_TIMEOUT=1m",
            "STUDIO_MCP_UPSTREAM_TIMEOUT=60000ms",
            "STUDIO_MCP_TOKEN_CACHE_SECONDS=300",
            "STUDIO_MCP_ALLOWED_ORIGINS=https://a.example.com:8443, http://a.example.com:443,"
                + " http://127.0.0.1, http://[::1]:3000")
        .run(context -> assertThat(context).hasNotFailed());
  }

  /** A secret from a file often brings the line break at the end of the file with it. */
  @Test
  void aLineBreakAtTheEndOfTheSecretStopsTheStartAndBlanksAreKept() {
    for (String ending : List.of("\n", "\r\n", "\r")) {
      runnerWithSecret(SECRET + ending)
          .run(
              context -> {
                assertThat(context).hasFailed();
                assertThat(rootCause(context.getStartupFailure()))
                    .hasMessage(
                        "fluxgate.studio.mcp.exchange.client-secret (environment variable"
                            + " STUDIO_MCP_CLIENT_SECRET) must not hold a line break or another"
                            + " control character");
                assertThat(allMessages(context.getStartupFailure())).doesNotContain(SECRET);
                assertThat(reportedValues(context.getStartupFailure())).doesNotContain(SECRET);
              });
    }

    runnerWithSecret(" a blank can belong to a secret ")
        .run(
            context ->
                assertThat(context.getBean(StudioMcpProperties.class).exchange().clientSecret())
                    .isEqualTo(" a blank can belong to a secret "));
  }

  /** Such names work between containers, but this program and some browsers do not take them. */
  @Test
  void aHostWithOtherCharactersIsAnsweredWithTheOnesThatItMayHold() {
    for (String host :
        List.of(
            "studio_ui:3000", "\uC2A4\uD29C\uB514\uC624.example.com", "studio.example.com:30o0")) {
      runner("STUDIO_MCP_CLIENT_SECRET=" + SECRET, "STUDIO_CONSOLE_URL=http://" + host)
          .run(
              context ->
                  assertThat(rootCause(context.getStartupFailure()))
                      .hasMessage(
                          "fluxgate.studio.mcp.changes.console-url (environment variable"
                              + " STUDIO_CONSOLE_URL) must name a host of letters from a to z,"
                              + " digits, dots and hyphens, and a port of digits, 65535 at most."
                              + " An underscore does not work, and a name with other letters needs"
                              + " its xn-- form"));
    }
  }

  @Test
  void aTimeLimitThatIsTooLongIsAnsweredWithTheUnitOfAPlainNumber() {
    runner("STUDIO_MCP_CLIENT_SECRET=" + SECRET, "STUDIO_MCP_UPSTREAM_TIMEOUT=8000")
        .run(
            context ->
                assertThat(rootCause(context.getStartupFailure()))
                    .hasMessage(
                        "fluxgate.studio.mcp.admin-api.timeout (environment variable"
                            + " STUDIO_MCP_UPSTREAM_TIMEOUT) must be longer than zero and at most"
                            + " 60 seconds, a plain number counts as seconds"));
  }

  /** Such a value never reaches the checks. The report of the framework shows it. */
  @Test
  void theReportAboutAValueOfTheWrongKindNamesTheVariable() {
    for (String pair :
        List.of(
            "STUDIO_MCP_CALLS_PER_MINUTE=many",
            "STUDIO_MCP_UPSTREAM_TIMEOUT=soon",
            "STUDIO_CHECK_REDIS_LIMITS=maybe",
            "STUDIO_MCP_LEGACY_CLIENTS=maybe")) {
      runner("STUDIO_MCP_CLIENT_SECRET=" + SECRET, pair)
          .run(
              context ->
                  assertThat(reportedValues(context.getStartupFailure()))
                      .as(pair)
                      .contains(pair.substring(0, pair.indexOf('=')))
                      .doesNotContain(SECRET));
    }
  }

  @Test
  void aWrongIssuerIsReportedAsTheIssuerAndNotAsAnAddressMadeOfIt() {
    for (String issuer :
        List.of("keycloak:8080/realms/fluxgate", "http://key cloak:8080/realms/fluxgate", "")) {
      runner("STUDIO_MCP_CLIENT_SECRET=" + SECRET, "KEYCLOAK_ISSUER_URI=" + issuer)
          .run(
              context ->
                  assertThat(rootCause(context.getStartupFailure()).getMessage())
                      .as(issuer)
                      .startsWith(
                          "fluxgate.studio.mcp.issuer-uri (environment variable"
                              + " KEYCLOAK_ISSUER_URI) "));
    }
  }

  @Test
  void noTextFormOfTheSettingsShowsTheSecret() {
    runner("STUDIO_MCP_CLIENT_SECRET=" + SECRET)
        .run(
            context -> {
              StudioMcpProperties properties = context.getBean(StudioMcpProperties.class);
              assertThat(properties.toString()).doesNotContain(SECRET).contains("hidden");
              assertThat(properties.exchange().toString()).doesNotContain(SECRET);
            });
  }

  @Test
  void aCacheBoundOfZeroSwitchesTheCacheOff() {
    runner("STUDIO_MCP_CLIENT_SECRET=" + SECRET, "STUDIO_MCP_TOKEN_CACHE_SECONDS=0")
        .run(
            context -> {
              StudioMcpProperties properties = context.getBean(StudioMcpProperties.class);
              assertThat(properties.exchange().cacheMax()).isEqualTo(Duration.ZERO);
            });
  }
}
