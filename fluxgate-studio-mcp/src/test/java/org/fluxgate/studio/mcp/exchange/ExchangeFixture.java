package org.fluxgate.studio.mcp.exchange;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.TestEnvironment;

/**
 * The exchange classes wired by hand against the stub issuer, with a clock that a test moves. It
 * starts at the real time, because the stub issuer stamps its tokens with the real time.
 */
final class ExchangeFixture implements AutoCloseable {

  /** A clock that stands still until a test moves it. */
  static final class MovableClock extends Clock {

    private volatile Instant now = Instant.now();

    void advance(Duration step) {
      now = now.plus(step);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  static final Duration CLOCK_SKEW = Duration.ofSeconds(10);

  final StubIssuer issuer = TestEnvironment.issuer();
  final MovableClock clock = new MovableClock();
  final StudioMcpProperties properties;
  final AuthorizationServerHttp http;
  final TokenExchangeClient client;
  final UpstreamTokenVerifier verifier;
  final UpstreamTokenService service;

  ExchangeFixture(Duration cacheMax) {
    this(cacheMax, UpstreamTokenService.DEFAULT_MAX_ENTRIES, List.of("user"));
  }

  ExchangeFixture(Duration cacheMax, int maxEntries, List<String> allowedRoles) {
    this.properties =
        new StudioMcpProperties(
            TestEnvironment.PUBLIC_URL,
            null,
            issuer.issuer(),
            issuer.jwkSetUri(),
            TestEnvironment.REQUIRED_SCOPE,
            CLOCK_SKEW,
            new StudioMcpProperties.Exchange(
                issuer.tokenEndpoint(),
                StubIssuer.CLIENT_ID,
                issuer.clientSecret(),
                StubIssuer.UPSTREAM_AUDIENCE,
                allowedRoles,
                Duration.ofSeconds(2),
                Duration.ofSeconds(3),
                cacheMax),
            new StudioMcpProperties.AdminApi(
                "http://localhost:8090", Duration.ofSeconds(2), Duration.ofSeconds(8), 8_388_608),
            new StudioMcpProperties.Changes("", true),
            new StudioMcpProperties.Limits(30, 32_768, 262_144),
            List.of(),
            List.of(),
            new StudioMcpProperties.LegacyClients(true));
    this.http =
        new AuthorizationServerHttp(
            properties.exchange().connectTimeout(), properties.exchange().readTimeout());
    this.client = new TokenExchangeClient(properties.exchange(), http);
    SigningKeys keys =
        new SigningKeys(properties.jwkSetUri(), http, () -> clock.millis() * 1_000_000);
    this.verifier = new UpstreamTokenVerifier(keys, properties, clock);
    this.service =
        new UpstreamTokenService(client, verifier, cacheMax, CLOCK_SKEW, clock, maxEntries);
  }

  /** The exchange for a token of the subject that expires after the given real seconds. */
  ExchangeOutcome obtain(String token, String subject, long expiresInSeconds) {
    return service.obtain(token, subject, clock.instant().plusSeconds(expiresInSeconds));
  }

  int exchanges(String subject) {
    return issuer.exchangesOf(subject).size();
  }

  @Override
  public void close() {
    http.close();
  }
}
