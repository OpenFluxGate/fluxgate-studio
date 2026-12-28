package org.fluxgate.studio.mcp.security;

import jakarta.servlet.DispatcherType;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.context.CallContextExtractor;
import org.fluxgate.studio.mcp.exchange.SigningKeys;
import org.fluxgate.studio.mcp.exchange.UpstreamTokenService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.server.resource.OAuth2ProtectedResourceMetadataClaimNames;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * The HTTP surface of the server. Deny by default, stateless and without cookies. Reachable without
 * a token are the health answer and the metadata documents that Spring Security serves. The MCP
 * endpoint needs a valid token with the required scope. No address, audience or metadata value is
 * ever taken from a request.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class SecurityConfiguration {

  static final String MCP_ENDPOINT = "/mcp";
  static final String HEALTH_ENDPOINT = "/actuator/health";
  static final String RESOURCE_NAME = "FluxGate Studio MCP";

  private static final String TOKEN_ERROR_URI = "https://tools.ietf.org/html/rfc6750#section-3.1";

  /** Puts the caller and the upstream access into the transport context of both transports. */
  @Bean
  CallContextExtractor callContextExtractor() {
    return new CallContextExtractor();
  }

  /**
   * Decoder for inbound tokens. The issuer, the expiry with the configured skew, the audience and
   * the subject are all required, on top of the signature and the token type. A token is taken only
   * in the spelling in which it was issued.
   */
  @Bean
  JwtDecoder jwtDecoder(SigningKeys keys, StudioMcpProperties properties, Clock clock) {
    JwtTimestampValidator timestamps = new JwtTimestampValidator(properties.clockSkew());
    timestamps.setAllowEmptyExpiryClaim(false);
    timestamps.setClock(clock);
    List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
    validators.add(timestamps);
    validators.add(new JwtIssuerValidator(properties.issuerUri()));
    validators.add(new JwtAudienceValidator(properties.publicUrl()));
    validators.add(SecurityConfiguration::requireSubject);
    JwtDecoder decoder = keys.decoder(JwtValidators.createDefaultWithValidators(validators));
    return token -> {
      if (!CanonicalToken.matches(token)) {
        throw new BadJwtException("Malformed token");
      }
      return decoder.decode(token);
    };
  }

  static OAuth2TokenValidatorResult requireSubject(Jwt jwt) {
    String subject = jwt.getSubject();
    if (subject == null || subject.isBlank()) {
      return OAuth2TokenValidatorResult.failure(
          new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN, "sub is required", TOKEN_ERROR_URI));
    }
    return OAuth2TokenValidatorResult.success();
  }

  @Bean
  SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      StudioMcpProperties properties,
      JwtDecoder jwtDecoder,
      UpstreamTokenService upstreamTokens)
      throws Exception {
    String scope = properties.requiredScope();
    BearerChallengeEntryPoint entryPoint =
        new BearerChallengeEntryPoint(properties.resourceMetadataUrl(), scope);
    InsufficientScopeAccessDeniedHandler deniedHandler =
        new InsufficientScopeAccessDeniedHandler(properties.resourceMetadataUrl(), scope);

    http.authorizeHttpRequests(
        authorize ->
            authorize
                .dispatcherTypeMatchers(DispatcherType.ERROR)
                .permitAll()
                .requestMatchers(HttpMethod.GET, HEALTH_ENDPOINT)
                .permitAll()
                .requestMatchers(MCP_ENDPOINT)
                .hasAuthority("SCOPE_" + scope)
                .anyRequest()
                .denyAll());

    http.sessionManagement(
        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
    http.csrf(AbstractHttpConfigurer::disable);
    http.requestCache(AbstractHttpConfigurer::disable);
    http.logout(AbstractHttpConfigurer::disable);
    http.formLogin(AbstractHttpConfigurer::disable);
    http.httpBasic(AbstractHttpConfigurer::disable);

    if (properties.allowedOrigins().isEmpty()) {
      http.cors(AbstractHttpConfigurer::disable);
    } else {
      http.cors(cors -> cors.configurationSource(corsSource(properties.allowedOrigins())));
    }

    http.exceptionHandling(
        handling ->
            handling.authenticationEntryPoint(entryPoint).accessDeniedHandler(deniedHandler));

    http.oauth2ResourceServer(
        resourceServer -> {
          resourceServer.jwt(
              jwt -> jwt.decoder(jwtDecoder).jwtAuthenticationConverter(scopeClaimOnly()));
          resourceServer.authenticationEntryPoint(entryPoint);
          resourceServer.withObjectPostProcessor(failureHandlerOf(entryPoint));
          resourceServer.accessDeniedHandler(deniedHandler);
          resourceServer.protectedResourceMetadata(
              metadata ->
                  metadata.protectedResourceMetadataCustomizer(
                      document -> {
                        document.resource(properties.publicUrl());
                        document.authorizationServer(properties.issuerUri());
                        document.scope(scope);
                        document.resourceName(RESOURCE_NAME);
                        document.claims(
                            claims ->
                                claims.remove(
                                    OAuth2ProtectedResourceMetadataClaimNames
                                        .TLS_CLIENT_CERTIFICATE_BOUND_ACCESS_TOKENS));
                      }));
        });

    http.addFilterAfter(
        new TokenExchangeFilter(
            upstreamTokens,
            entryPoint,
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, MCP_ENDPOINT)),
        AuthorizationFilter.class);
    return http.build();
  }

  // By default a token without the claim scope is asked for the claim scp as well.
  private static JwtAuthenticationConverter scopeClaimOnly() {
    JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
    scopes.setAuthoritiesClaimName("scope");
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(scopes);
    return converter;
  }

  // The resource server has no setting for the failure handler, so the finished filter gets it.
  private static ObjectPostProcessor<BearerTokenAuthenticationFilter> failureHandlerOf(
      BearerChallengeEntryPoint entryPoint) {
    return new ObjectPostProcessor<>() {
      @Override
      public <O extends BearerTokenAuthenticationFilter> O postProcess(O filter) {
        filter.setAuthenticationFailureHandler(new BearerFailureHandler(entryPoint));
        return filter;
      }
    };
  }

  private static UrlBasedCorsConfigurationSource corsSource(List<String> allowedOrigins) {
    CorsConfiguration configuration = new CorsConfiguration();
    configuration.setAllowedOrigins(allowedOrigins);
    configuration.setAllowedMethods(List.of("POST", "GET", "OPTIONS"));
    configuration.setAllowedHeaders(
        List.of(
            "Authorization",
            "Content-Type",
            "Accept",
            "MCP-Protocol-Version",
            "Mcp-Method",
            "Mcp-Name",
            "Mcp-Session-Id",
            "Last-Event-ID"));
    configuration.setExposedHeaders(List.of("WWW-Authenticate", "Retry-After"));
    configuration.setAllowCredentials(false);
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", configuration);
    return source;
  }
}
