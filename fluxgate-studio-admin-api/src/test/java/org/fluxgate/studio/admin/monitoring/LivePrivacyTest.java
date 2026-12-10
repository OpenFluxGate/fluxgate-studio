package org.fluxgate.studio.admin.monitoring;

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.fluxgate.studio.admin.dto.response.RateBandResponse;
import org.fluxgate.studio.admin.dto.response.RuleResponse;
import org.junit.jupiter.api.Test;

class LivePrivacyTest {
  static final String SECRET = "test-only-fingerprint-secret-32-characters";
  final LivePrivacy privacy = new LivePrivacy(SECRET);

  static RuleResponse rule(String id, String scope, String set) {
    return new RuleResponse(
        id,
        id,
        true,
        scope,
        null,
        null,
        List.of(new RateBandResponse(1, 50, null), new RateBandResponse(60, 100, null)),
        set,
        List.of(),
        Map.of(),
        1);
  }

  @Test
  void fingerprintsAreStableAndSecretAndRuleSpecific() {
    String first = privacy.fingerprint("a", "r", "ip", "203.0.113.42");
    assertThat(first)
        .matches("ip#[a-f0-9]{24}")
        .isEqualTo(privacy.fingerprint("a", "r", "ip", "203.0.113.42"));
    assertThat(first).isNotEqualTo(privacy.fingerprint("a", "r2", "ip", "203.0.113.42"));
    assertThat(first).isNotEqualTo(privacy.fingerprint("b", "r", "ip", "203.0.113.42"));
    assertThat(first)
        .isNotEqualTo(
            new LivePrivacy(SECRET + "different").fingerprint("a", "r", "ip", "203.0.113.42"));
    assertThatThrownBy(() -> new LivePrivacy("short")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new LiveRollupProperties(true, ""))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(new LiveRollupProperties(false, "").enabled()).isFalse();
  }

  @Test
  void canonicalVectorsIncludeTheSetEvenWhenRuleIdAndScopeMatch() {
    assertThat(privacy.fingerprint("a", "shared", "ip", "203.0.113.42"))
        .isEqualTo("ip#0826721bb4451b6d1beab24f");
    assertThat(privacy.fingerprint("b", "shared", "ip", "203.0.113.42"))
        .isEqualTo("ip#013b5a61e65041c1d24b7982");
  }

  @Test
  void normalizedDefaultSetAndInstanceIndependentContextIdentifyTheSameBucket() {
    Document event = new Document("ruleId", "shared").append("clientIp", "203.0.113.42");
    var implicit = privacy.identify(event, rule("shared", "PER_IP", null));
    var explicit = privacy.identify(event, rule("shared", "PER_IP", "default"));
    assertThat(implicit).isEqualTo(explicit);
    event.append("instance", "another-instance");
    assertThat(privacy.identify(event, rule("shared", "PER_IP", "default"))).isEqualTo(explicit);
    assertThat(privacy.fingerprint(null, "shared", "ip", "203.0.113.42")).isEqualTo(explicit.k());
  }

  @Test
  void rankingContextSeparatesSetsAndLiveBucketsAndNormalizesDefault() {
    String first = privacy.rejectedFingerprint("a", "private-user");
    assertThat(first).isEqualTo(privacy.rejectedFingerprint("a", "private-user"));
    assertThat(first).isNotEqualTo(privacy.rejectedFingerprint("b", "private-user"));
    assertThat(first)
        .isNotEqualTo(privacy.fingerprint("a", "top-rejected", "user", "private-user"));
    assertThat(privacy.rejectedFingerprint(null, "private-user"))
        .isEqualTo(privacy.rejectedFingerprint("default", "private-user"));
  }

  @Test
  void resolvesAllScopesWithoutGuessingFallbacks() {
    Document event =
        new Document("ruleId", "r")
            .append("clientIp", "203.0.113.42")
            .append("userId", "private-user")
            .append("apiKey", "sha256:private-api-key");
    for (String scope : List.of("PER_IP", "PER_USER", "PER_API_KEY", "GLOBAL", "CUSTOM")) {
      var value = privacy.identify(event, rule("r", scope, "a"));
      assertThat(value.label())
          .doesNotContain("203.0.113.42", "private-user", "sha256:private-api-key");
      assertThat(value.capacity()).isEqualTo(50L);
    }
    assertThat(privacy.identify(event, rule("r", "PER_IP", "a")).label()).isEqualTo("203.0.113.x");
    assertThat(
            privacy
                .identify(new Document("clientIp", "203.0.113.42"), rule("r", "PER_USER", "a"))
                .kind())
        .isEqualTo("unknown");
    assertThat(privacy.identify(event, null).kind()).isEqualTo("unknown");
    assertThat(LivePrivacy.mask("ip", "2001:db8::abcd")).isEqualTo("ip:masked");
    assertThat(LivePrivacy.mask("user", "abc")).isEqualTo("user:****");
  }

  @Test
  void normalizesUntrustedPathsAndMethods() {
    assertThat(LivePrivacy.endpoint("/api/v1/customer/private-user?ip=203.0.113.42#fragment"))
        .isEqualTo("/api/v1/{segment}/{segment}");
    assertThat(LivePrivacy.endpoint(null)).isEqualTo("/");
    assertThat(LivePrivacy.endpoint("/a/b/c/d/e/f/g/h"))
        .isEqualTo("/{segment}/{segment}/{segment}/{segment}/{segment}/{segment}/{segment}");
    assertThat(LivePrivacy.method("get")).isEqualTo("GET");
    assertThat(LivePrivacy.method("private-user")).isEqualTo("OTHER");
    assertThat(LivePrivacy.method(null)).isEqualTo("OTHER");
  }
}
