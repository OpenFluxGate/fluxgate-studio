package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The one spelling of a token. The parts are the texts a, ab and abc, and the bytes FB FF. */
class CanonicalTokenTest {

  @Test
  void threePartsInTheUsualFormAreTaken() {
    for (String token : List.of("YQ.YWI.YWJj", "-_8.YWI.YWJj", "YQ.YWI.")) {
      assertThat(CanonicalToken.matches(token)).as(token).isTrue();
    }
  }

  @Test
  void everyOtherSpellingOfTheSameBytesIsRefused() {
    for (String token :
        List.of(
            "YQ==.YWI.YWJj",
            "YR.YWI.YWJj",
            "+/8.YWI.YWJj",
            "Y~Q.YWI.YWJj",
            "YQ.YWI.YWJj~",
            "YQ.Y.YWJj",
            "YQ.YWI",
            "YQ.YWI.YWJj.",
            "YQ.YWI.YWJj.YQ",
            "")) {
      assertThat(CanonicalToken.matches(token)).as(token).isFalse();
    }
  }
}
