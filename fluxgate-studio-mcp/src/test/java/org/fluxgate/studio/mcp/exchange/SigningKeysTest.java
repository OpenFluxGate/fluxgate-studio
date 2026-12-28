package org.fluxgate.studio.mcp.exchange;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/** What counts as an answer of the key set address, seen through a decoder. */
@ExtendWith(OutputCaptureExtension.class)
class SigningKeysTest {

  private static final String NO_KEY_SET = "the key set address sent no key set";
  private static final String NO_USABLE_KEY = "the key set address sent no RSA key for signatures";

  private final AtomicLong nanos = new AtomicLong();
  private final StubIssuer issuer = StubIssuer.start(List.of("some-audience"));
  private final AuthorizationServerHttp http =
      new AuthorizationServerHttp(Duration.ofSeconds(2), Duration.ofSeconds(3));
  private final JwtDecoder decoder =
      new SigningKeys(issuer.jwkSetUri(), http, nanos::get)
          .decoder(jwt -> OAuth2TokenValidatorResult.success());

  @AfterEach
  void stop() {
    http.close();
    issuer.close();
  }

  private void pass(Duration time) {
    nanos.addAndGet(time.toNanos());
  }

  private static String keySet(JWK... keys) {
    return new JWKSet(List.of(keys)).toPublicJWKSet().toString();
  }

  /** Bodies that hold nothing a token could be checked with, each with the reason in the log. */
  private static Map<String, String> uselessBodies() throws Exception {
    Map<String, String> bodies = new LinkedHashMap<>();
    bodies.put("", NO_KEY_SET);
    bodies.put("<html>restarting</html>", NO_KEY_SET);
    bodies.put("null", NO_KEY_SET);
    bodies.put("{}", NO_KEY_SET);
    bodies.put("{\"keys\":[]}", NO_USABLE_KEY);
    bodies.put(keySet(new ECKeyGenerator(Curve.P_256).generate()), NO_USABLE_KEY);
    bodies.put(
        keySet(new RSAKeyGenerator(2048).keyUse(KeyUse.ENCRYPTION).generate()), NO_USABLE_KEY);
    bodies.put(
        keySet(new RSAKeyGenerator(2048).algorithm(JWSAlgorithm.RS512).generate()), NO_USABLE_KEY);
    return bodies;
  }

  private static List<String> warnings(CapturedOutput output) {
    return output.getAll().lines().filter(line -> line.contains("signing keys")).toList();
  }

  @Test
  void anAnswerWithoutAUsableKeyNeverReplacesTheKnownKeys(CapturedOutput output) throws Exception {
    String token = issuer.mint("keys-known");
    assertThat(decoder.decode(token).getSubject()).isEqualTo("keys-known");
    pass(Duration.ofMinutes(5));

    List<String> reasons = new ArrayList<>();
    uselessBodies()
        .forEach(
            (body, reason) -> {
              issuer.keySetBody(body);
              pass(Duration.ofSeconds(5));
              assertThat(decoder.decode(token).getSubject()).as(body).isEqualTo("keys-known");
              reasons.add(reason);
            });
    issuer.keySetFailing(true);
    pass(Duration.ofSeconds(5));
    assertThat(decoder.decode(token).getSubject()).isEqualTo("keys-known");
    reasons.add("the key set address answered with status 500");
    issuer.close();
    pass(Duration.ofSeconds(5));
    assertThat(decoder.decode(token).getSubject()).isEqualTo("keys-known");
    reasons.add("the key set address gave no usable answer, ConnectException");

    List<String> lines = warnings(output);
    assertThat(lines).hasSameSizeAs(reasons);
    for (int i = 0; i < lines.size(); i++) {
      assertThat(lines.get(i)).contains("could not be fetched, " + reasons.get(i) + ". ");
    }
  }

  @Test
  void aTokenIsNotCalledWrongWhileNoUsableKeyWasEverSeen() throws Exception {
    String token = issuer.mint("keys-none");
    for (String body : uselessBodies().keySet()) {
      issuer.keySetBody(body);
      assertThatThrownBy(() -> decoder.decode(token))
          .as(body)
          .isInstanceOf(JwtException.class)
          .isNotInstanceOf(BadJwtException.class);
      pass(Duration.ofSeconds(5));
    }
    issuer.keySetBody(null);
    assertThat(decoder.decode(token).getSubject()).isEqualTo("keys-none");
    assertThatThrownBy(() -> decoder.decode(issuer.mint(issuer.token("keys-none").key("unknown"))))
        .as("a good key set does not hold this key")
        .isInstanceOf(BadJwtException.class);
  }

  @Test
  void aKeyForAnotherPurposeBesideTheRightOneDoesNoHarm() throws Exception {
    JWK own = JWKSet.parse(http.get(URI.create(issuer.jwkSetUri())).body()).getKeys().get(0);
    JWK other =
        new RSAKeyGenerator(2048)
            .keyUse(KeyUse.ENCRYPTION)
            .algorithm(JWEAlgorithm.RSA_OAEP)
            .generate();
    issuer.keySetBody(keySet(other, own));
    assertThat(decoder.decode(issuer.mint("keys-two")).getSubject()).isEqualTo("keys-two");
  }
}
