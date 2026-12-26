package org.fluxgate.studio.mcp.exchange;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.io.IOException;
import java.net.URI;
import java.text.ParseException;
import java.util.function.LongSupplier;
import org.fluxgate.studio.mcp.text.CauseName;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * The signing keys of the authorization server, fetched from its key set address and kept for a few
 * minutes. Inbound tokens and exchanged tokens are verified against this one key set, so a decoder
 * for either kind is made here. Only RS256 signatures are accepted.
 */
public final class SigningKeys {

  private static final JWKSelector RS256_KEYS =
      new JWKSelector(JWKMatcher.forJWSHeader(new JWSHeader(JWSAlgorithm.RS256)));

  private final JWKSource<SecurityContext> source;

  public SigningKeys(String jwkSetUri, AuthorizationServerHttp http) {
    this(jwkSetUri, http, System::nanoTime);
  }

  /** With a time source in nanoseconds that never goes back. */
  SigningKeys(String jwkSetUri, AuthorizationServerHttp http, LongSupplier nanos) {
    URI address = URI.create(jwkSetUri);
    this.source = new KeptKeySet(() -> fetch(address, http), http.timeLimit(), nanos);
  }

  /** A decoder that checks the signature with these keys and the claims with the validator. */
  public JwtDecoder decoder(OAuth2TokenValidator<Jwt> validator) {
    NimbusJwtDecoder decoder =
        NimbusJwtDecoder.withJwkSource(source).jwsAlgorithm(SignatureAlgorithm.RS256).build();
    decoder.setJwtValidator(validator);
    return decoder;
  }

  /** An answer that no token can be checked with counts as a failure, so it replaces no key. */
  private static JWKSet fetch(URI address, AuthorizationServerHttp http) throws IOException {
    AuthorizationServerHttp.Answer answer;
    try {
      answer = http.get(address);
    } catch (IOException e) {
      throw new IOException("the key set address gave no usable answer, " + CauseName.of(e), e);
    }
    if (answer.status() != 200) {
      throw new IOException("the key set address answered with status " + answer.status());
    }
    JWKSet keys = parse(answer.body());
    if (RS256_KEYS.select(keys).isEmpty()) {
      throw new IOException("the key set address sent no RSA key for signatures");
    }
    return keys;
  }

  // The parser reports some texts that are no key set with an unchecked exception.
  private static JWKSet parse(String body) throws IOException {
    try {
      return JWKSet.parse(body);
    } catch (ParseException | RuntimeException e) {
      throw new IOException("the key set address sent no key set", e);
    }
  }
}
