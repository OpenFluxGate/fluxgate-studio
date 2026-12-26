package org.fluxgate.studio.mcp.exchange;

import java.time.Clock;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires everything that talks to the authorization server. */
@Configuration(proxyBeanMethods = false)
public class ExchangeConfiguration {

  /** The key set is fetched with the timeouts of the exchange, because it is the same server. */
  @Bean(destroyMethod = "close")
  AuthorizationServerHttp authorizationServerHttp(StudioMcpProperties properties) {
    return new AuthorizationServerHttp(
        properties.exchange().connectTimeout(), properties.exchange().readTimeout());
  }

  @Bean
  SigningKeys signingKeys(StudioMcpProperties properties, AuthorizationServerHttp http) {
    return new SigningKeys(properties.jwkSetUri(), http);
  }

  @Bean
  TokenExchangeClient tokenExchangeClient(
      StudioMcpProperties properties, AuthorizationServerHttp http) {
    return new TokenExchangeClient(properties.exchange(), http);
  }

  @Bean
  UpstreamTokenVerifier upstreamTokenVerifier(
      SigningKeys keys, StudioMcpProperties properties, Clock clock) {
    return new UpstreamTokenVerifier(keys, properties, clock);
  }

  @Bean
  UpstreamTokenService upstreamTokenService(
      TokenExchangeClient client,
      UpstreamTokenVerifier verifier,
      StudioMcpProperties properties,
      Clock clock) {
    return new UpstreamTokenService(
        client, verifier, properties.exchange().cacheMax(), properties.clockSkew(), clock);
  }
}
