package org.fluxgate.studio.mcp.exchange;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;

/**
 * Checks a token that the exchange returned before anything uses it. The signature, the issuer, the
 * expiry and the audience must fit, the subject must be the subject of the caller, and the token
 * may carry no realm role outside the allowed ones. A token that fails is never used.
 */
public final class UpstreamTokenVerifier {

  private static final int MAX_LISTED_ROLES = 10;

  private final JwtDecoder decoder;
  private final StudioMcpProperties.Exchange exchange;

  public UpstreamTokenVerifier(SigningKeys keys, StudioMcpProperties properties, Clock clock) {
    this.exchange = properties.exchange();
    JwtTimestampValidator timestamps = new JwtTimestampValidator(properties.clockSkew());
    timestamps.setAllowEmptyExpiryClaim(false);
    timestamps.setClock(clock);
    List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
    validators.add(timestamps);
    validators.add(new JwtIssuerValidator(properties.issuerUri()));
    validators.add(new JwtAudienceValidator(exchange.audience()));
    this.decoder = keys.decoder(JwtValidators.createDefaultWithValidators(validators));
  }

  /** The result of one check. */
  public sealed interface Verdict {

    /** The token may be used until it expires. */
    record Accepted(Instant expiresAt) implements Verdict {}

    /** The token must not be used. The reason is safe to log. */
    record Refused(String reason) implements Verdict {}

    /** The signing keys could not be fetched, so nothing can be said about the token. */
    record KeysUnavailable() implements Verdict {}
  }

  public Verdict verify(String token, String expectedSubject) {
    Jwt jwt;
    try {
      jwt = decoder.decode(token);
    } catch (BadJwtException e) {
      return new Verdict.Refused(
          "the exchanged token failed verification, " + LogText.safe(e.getMessage()));
    } catch (JwtException e) {
      return new Verdict.KeysUnavailable();
    }
    if (expectedSubject == null || !expectedSubject.equals(jwt.getSubject())) {
      return new Verdict.Refused("the exchanged token names another subject than the caller");
    }
    List<String> roles;
    try {
      roles = realmRoles(jwt);
    } catch (IllegalArgumentException e) {
      return new Verdict.Refused("the realm roles of the exchanged token cannot be read");
    }
    List<String> offending = new ArrayList<>();
    for (String role : roles) {
      if (!exchange.allowsRole(role)) {
        offending.add(LogText.safe(role));
      }
    }
    if (!offending.isEmpty()) {
      int listed = Math.min(offending.size(), MAX_LISTED_ROLES);
      return new Verdict.Refused(
          "the exchanged token carries "
              + offending.size()
              + " realm roles that are not allowed, "
              + offending.subList(0, listed));
    }
    return new Verdict.Accepted(jwt.getExpiresAt());
  }

  private static List<String> realmRoles(Jwt jwt) {
    Object realmAccess = jwt.getClaim("realm_access");
    if (realmAccess == null) {
      return List.of();
    }
    if (!(realmAccess instanceof Map<?, ?> map)) {
      throw new IllegalArgumentException("realm access is not an object");
    }
    Object roles = map.get("roles");
    if (roles == null) {
      return List.of();
    }
    if (!(roles instanceof List<?> values)) {
      throw new IllegalArgumentException("realm roles are not a list");
    }
    List<String> names = new ArrayList<>();
    for (Object value : values) {
      if (!(value instanceof String name)) {
        throw new IllegalArgumentException("a realm role is not text");
      }
      names.add(name);
    }
    return names;
  }
}
