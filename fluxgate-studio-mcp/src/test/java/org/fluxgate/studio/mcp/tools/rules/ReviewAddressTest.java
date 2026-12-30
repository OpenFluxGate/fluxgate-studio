package org.fluxgate.studio.mcp.tools.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.junit.jupiter.api.Test;

/** The form of an address of a prepared change, down to its check value. */
class ReviewAddressTest {

  private static final String CONSOLE = "https://studio.example.com";

  @Test
  void theCheckValueCoversThePageAndEveryPartAsTheyAreRead() {
    CRC32 crc = new CRC32();
    crc.update("change\nrule=a\nname=\uAC00 b".getBytes(StandardCharsets.UTF_8));

    assertThat(
            ReviewAddress.ofChange(CONSOLE).with("rule", "a").with("name", "\uAC00 b").toString())
        .isEqualTo(
            CONSOLE
                + "/rules/change?rule=a&name=%EA%B0%80%20b&check="
                + "%08x".formatted(crc.getValue()));
  }

  @Test
  void onlyWhatChangesStandsInTheAddress() {
    ReviewAddress address = ReviewAddress.ofChange(CONSOLE).with("rule", "a");
    address.change("state", "on", "on");
    assertThat(address.changesSomething()).isFalse();

    address.change("state", "off", "on");
    address.change("limit.60", ReviewAddress.NONE, "5.TOKEN_BUCKET");
    assertThat(address.changesSomething()).isTrue();
    assertThat(address.toString())
        .startsWith(
            CONSOLE
                + "/rules/change?rule=a&state=off&was.state=on&limit.60=none"
                + "&was.limit.60=5.TOKEN_BUCKET&check=");
  }

  @Test
  void noCharacterIsLeftThatAMessengerReadsAsMarkup() {
    assertThat(
            ReviewAddress.ofNewRule(CONSOLE)
                .with("name", "*a* + b & c = d # e ~ _f_ (g)")
                .toString())
        .startsWith(
            CONSOLE
                + "/rules/new?name=%2Aa%2A%20%2B%20b%20%26%20c%20%3D%20d%20%23%20e%20%7E%20_f_"
                + "%20%28g%29&check=");
  }

  @Test
  void anAddressHasAnUpperBound() {
    String shortest = ReviewAddress.ofNewRule(CONSOLE).with("name", "").toString();
    int room = ReviewAddress.MAX_CHARACTERS - shortest.length();
    assertThat(ReviewAddress.ofNewRule(CONSOLE).with("name", "a".repeat(room)).toString())
        .hasSize(2_000);
    ReviewAddress tooLong = ReviewAddress.ofNewRule(CONSOLE).with("name", "a".repeat(room + 1));
    assertThatThrownBy(tooLong::toString)
        .isInstanceOf(ToolFailure.class)
        .hasMessageStartingWith("The address of this change would be longer than 2000 characters.");
  }
}
