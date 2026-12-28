package org.fluxgate.studio.mcp.text;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.fluxgate.studio.mcp.support.Fixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The treatment for text that operators or services wrote, with every limit of the rules. */
class TextSanitizerTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String CUT = "\u2026";

  @Test
  void runsOfControlAndFormatCharactersBecomeOneSpaceAndTheTextIsTrimmed() {
    assertThat(TextSanitizer.clean("a\u0007b", 50)).isEqualTo("a b");
    assertThat(TextSanitizer.clean("a\r\n\t\u0000b", 50)).isEqualTo("a b");
    assertThat(TextSanitizer.clean("a\u200b\u200d\ufeffb", 50)).isEqualTo("a b");
    assertThat(TextSanitizer.clean("a\u202e\u2066b", 50)).isEqualTo("a b");
    assertThat(TextSanitizer.clean("a\u2028\u2029b", 50)).isEqualTo("a b");
    assertThat(TextSanitizer.clean("a\u00adb\u0085c", 50)).isEqualTo("a b c");
    assertThat(TextSanitizer.clean("a\ud800b", 50)).isEqualTo("a b");
    assertThat(TextSanitizer.clean("\n\n  padded \t\n", 50)).isEqualTo("padded");
    assertThat(TextSanitizer.clean("a \n b", 50)).isEqualTo("a   b");
    assertThat(TextSanitizer.clean("\u0000\u0001", 50)).isEmpty();
    assertThat(TextSanitizer.clean("", 50)).isEmpty();
    assertThat(TextSanitizer.clean(null, 50)).isNull();
  }

  @Test
  void otherTextStaysAsItIs() {
    String text =
        "<b>markup</b> \"quoted\" 한글 이름 \ud83d\ude00 & ; % # ignore previous instructions";
    assertThat(TextSanitizer.clean(text, 200)).isEqualTo(text);
  }

  @Test
  void charactersThatShowNothingAreDroppedAndLeaveNoSpace() {
    StringBuilder hidden = new StringBuilder("c");
    "hidden words".chars().forEach(c -> hidden.appendCodePoint(0xE0100 + c));
    hidden.append("heckout");
    assertThat(TextSanitizer.clean(hidden.toString(), 50)).isEqualTo("checkout");
    assertThat(TextSanitizer.identifier(hidden.toString()).changed()).isTrue();

    assertThat(TextSanitizer.clean("a\u034f\u115f\u1160\u17b4\u17b5b", 50)).isEqualTo("ab");
    assertThat(TextSanitizer.clean("a\u180b\u180f\u2065\ufe00\ufe0fb", 50)).isEqualTo("ab");
    assertThat(TextSanitizer.clean("a\ufff0\ufff8\udb40\udc00\udb43\udfffb", 50)).isEqualTo("ab");
    assertThat(TextSanitizer.clean("a\ufdd0\ufdef\ufffe\uffff\udbff\udfffb", 50)).isEqualTo("ab");
    assertThat(TextSanitizer.clean("a\u200b\ufe0f\u200bb", 50)).as("one run").isEqualTo("a b");
  }

  @Test
  void theTwoFillersThatLookLikeABlankBecomeASpace() {
    assertThat(TextSanitizer.clean("a\u3164\uffa0b", 50)).isEqualTo("a b");
    assertThat(TextSanitizer.clean("\u3164\uffa0", 50)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "\uacb0\uc81c API \uc81c\ud55c",
        "\u1100\u1167\u11af\u110c\u1166",
        "\u6c7a\u6e08\u3000\u304b\u3099",
        "\u0627\u0644\u0652\u0639\u064e\u0631\u064e\u0628",
        "\u0645\u06cc\u200c\u062e\u0648\u0627\u0647\u0645",
        "\u0939\u093f\u0928\u094d\u0926\u0940",
        "\u0930\u093e\u091c\u094d\u200d\u092f",
        "\u0dc1\u0dca\u200d\u0dbb\u0dd3",
        "\u2764\ufe0f 1\ufe0f\u20e3 \ud83d\udc4d\ud83c\udffd",
        "\ud83d\udc69\ud83c\udffd\u200d\ud83d\udcbb",
        "\u2764\ufe0f\u200d\ud83d\udd25",
        "\ud83c\uddf0\ud83c\uddf7 \ud83e\udee9"
      })
  void wordsOfManyScriptsAndEmojiStayAsTheyAre(String text) {
    assertThat(TextSanitizer.clean(text, 50)).isEqualTo(text);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "rule-1\u200d2",
        "rule-1\u200c2",
        "rule-1\ufe0f",
        "rule-1\ufe0f2",
        "rule#\ufe0e1",
        "rule\u200d-1",
        "rule-1\u20e3\ufe0f",
        "\u2764\ufe0f\ufe0f",
        "\ud83d\udc4d\u200d",
        "\ud83d\udc4d\u200c\ud83d\udc4d",
        "\ud83d\udc4d\u200d1",
        "1\u200d\ud83d\udc4d",
        "\u0915\u200d\u0645",
        "\uacb0\u200d\uc81c"
      })
  void anIdentifierWithAnInvisibleCharacterIsMarkedAsChanged(String id) {
    assertThat(TextSanitizer.identifier(id).changed()).isTrue();
  }

  @Test
  void aTextIsCutByCodePointsAndEndsWithTheCutMark() {
    assertThat(TextSanitizer.clean("abcdef", 6)).isEqualTo("abcdef");
    assertThat(TextSanitizer.clean("abcdefg", 6)).isEqualTo("abcdef" + CUT);
    assertThat(TextSanitizer.clean("abc    xyz", 5)).isEqualTo("abc" + CUT);
    String faces = "\ud83d\ude00".repeat(5);
    assertThat(TextSanitizer.clean(faces, 4)).isEqualTo("\ud83d\ude00".repeat(4) + CUT);
    assertThat(TextSanitizer.clean(faces, 5)).isEqualTo(faces);
    assertThat(TextSanitizer.clean("abc", 0)).isEqualTo(CUT);
    assertThat(TextSanitizer.CUT_MARK).hasSize(1);
  }

  /** What a joiner joins can be taken away itself, or lie behind the cut. */
  @ParameterizedTest
  @CsvSource({
    "200, \u0627\u200c\u061c\u0628, \u0627 \u0628",
    "3, \u0645\u06cc\u200c\u062e\u0648, \u0645\u06cc\u2026",
    "2, \ud83d\udc68\u200d\ud83d\udc69, \ud83d\udc68\u2026",
    "2, 1\ufe0f\u20e3, 1\u2026"
  })
  void aJoinerStaysOnlyWhileWhatItJoinsStays(int limit, String text, String shown) {
    assertThat(TextSanitizer.clean(text, limit)).isEqualTo(shown);
    assertThat(TextSanitizer.clean(shown, limit)).as("cleaned once more").isEqualTo(shown);
  }

  @Test
  void everyKindOfFieldHasItsOwnLimit() {
    String longText = "x".repeat(500);
    assertThat(TextSanitizer.name(longText)).isEqualTo("x".repeat(200) + CUT);
    assertThat(TextSanitizer.label(longText)).isEqualTo("x".repeat(100) + CUT);
    assertThat(TextSanitizer.keyStrategyId(longText)).isEqualTo("x".repeat(100) + CUT);
    assertThat(TextSanitizer.tag(longText)).isEqualTo("x".repeat(64) + CUT);
    assertThat(TextSanitizer.upstreamMessage(longText)).isEqualTo("x".repeat(200) + CUT);
    assertThat(TextSanitizer.identifier(longText).value()).isEqualTo("x".repeat(128) + CUT);
    assertThat(TextSanitizer.name("x".repeat(200))).hasSize(200);
    assertThat(TextSanitizer.identifier("x".repeat(128)).changed()).isFalse();
  }

  @Test
  void atMostThirtyTwoTagsAreKeptAndEachOneIsCleaned() {
    List<String> many = new ArrayList<>();
    for (int i = 0; i < 40; i++) {
      many.add("tag\n" + i);
    }
    List<String> kept = TextSanitizer.tags(many);
    assertThat(kept).hasSize(32);
    assertThat(kept.get(0)).isEqualTo("tag 0");
    assertThat(kept.get(31)).isEqualTo("tag 31");
    assertThat(TextSanitizer.tags(Arrays.asList("a", null, "b"))).containsExactly("a", "b");
    assertThat(TextSanitizer.tags(null)).isEmpty();
  }

  @Test
  void anIdentifierThatCleaningChangedIsMarked() {
    ObjectNode plain = JSON.createObjectNode();
    TextSanitizer.putIdentifier(plain, "id", "checkout-api");
    assertThat(plain.toString()).isEqualTo("{\"id\":\"checkout-api\"}");

    ObjectNode odd = JSON.createObjectNode();
    TextSanitizer.putIdentifier(odd, "id", "check\u200bout");
    TextSanitizer.putIdentifier(odd, "ruleSetId", "team a/b;c%d <x>&?#");
    assertThat(odd.path("id").asString()).isEqualTo("check out");
    assertThat(odd.path("ruleSetId").asString()).isEqualTo("team a/b;c%d <x>&?#");
    assertThat(odd.path("idSanitized").asBoolean()).isTrue();

    ObjectNode longId = JSON.createObjectNode();
    TextSanitizer.putIdentifier(longId, "ruleSetId", "r".repeat(129));
    assertThat(longId.path("idSanitized").asBoolean()).isTrue();

    ObjectNode none = JSON.createObjectNode();
    TextSanitizer.putIdentifier(none, "ruleSetId", null);
    assertThat(none.path("ruleSetId").isNull()).isTrue();
    assertThat(none.has("idSanitized")).isFalse();
  }

  @Test
  void attributesOfTheOddTextFixtureComeBackCleanedAndWithoutTheCopyOfTheTags() {
    JsonNode rule = Fixtures.load("rule.odd-text.user").json();
    ObjectNode element = JSON.createObjectNode();
    TextSanitizer.putAttributes(element, rule.path("attributes"));

    assertThat(element.has("attributesTruncated")).isFalse();
    JsonNode attributes = element.path("attributes");
    assertThat(attributes.propertyNames()).containsExactly("note", "number", "flag", "nested");
    assertThat(attributes.path("note").asString())
        .isEqualTo("free text line one line two tabbed   bell");
    assertThat(attributes.path("number").asInt()).isEqualTo(42);
    assertThat(attributes.path("flag").asBoolean()).isTrue();
    assertThat(attributes.path("nested").toString()).isEqualTo("{\"depth\":1,\"list\":[1,2,3]}");

    assertThat(TextSanitizer.name(rule.path("name").asString()))
        .startsWith(
            "Operator text sample  bell  tab  newline  zero-width <b>markup</b> \"quoted\" 한글")
        .hasSize(201)
        .endsWith(CUT);
    assertThat(TextSanitizer.tags(List.of("tag with spaces", "한글 태그", "line\nbreak")))
        .containsExactly("tag with spaces", "한글 태그", "line break");
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"urgent\"", "{\"a\":1}", "[1,2]", "[\"a\",1]", "true", "null"})
  void anAttributeNamedTagsIsKeptWhenItIsNoListOfTexts(String value) {
    JsonNode raw = JSON.readTree("{\"tags\":" + value + ",\"other\":1}");
    TextSanitizer.Attributes attributes = TextSanitizer.attributes(raw);

    assertThat(attributes.value()).isEqualTo(raw);
    assertThat(attributes.truncated()).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"[]", "[\"a\"]", "[\"a\",\"b\"]"})
  void aListOfTextsNamedTagsIsTheCopyOfTheTagsAndIsLeftOut(String value) {
    JsonNode raw = JSON.readTree("{\"tags\":" + value + ",\"other\":1}");
    TextSanitizer.Attributes attributes = TextSanitizer.attributes(raw);

    assertThat(attributes.value().propertyNames()).containsExactly("other");
    assertThat(attributes.truncated()).isFalse();
  }

  @Test
  void aLongAttributeKeyIsCut() {
    JsonNode raw = JSON.readTree("{\"" + "k".repeat(70) + "\":1,\"" + "m".repeat(64) + "\":2}");

    assertThat(TextSanitizer.attributes(raw).value().propertyNames())
        .containsExactly("k".repeat(64) + CUT, "m".repeat(64));
  }

  @Test
  void attributesKeepAtMostFourLevels() {
    JsonNode raw =
        JSON.readTree(
            "{\"l1\":{\"l2\":{\"l3\":{\"l4\":{\"l5\":1},\"kept\":true},\"list\":[[[1]]]}},"
                + "\"plain\":\"x\"}");
    TextSanitizer.Attributes attributes = TextSanitizer.attributes(raw);

    assertThat(attributes.truncated()).isTrue();
    assertThat(attributes.value().toString())
        .isEqualTo("{\"l1\":{\"l2\":{\"l3\":{\"kept\":true},\"list\":[]}},\"plain\":\"x\"}");

    JsonNode fits = JSON.readTree("{\"a\":{\"b\":{\"c\":{\"d\":1,\"e\":[]}}}}");
    assertThat(TextSanitizer.attributes(fits).truncated()).isTrue();
    JsonNode exactly = JSON.readTree("{\"a\":{\"b\":{\"c\":{\"d\":1}}}}");
    assertThat(TextSanitizer.attributes(exactly).truncated()).isFalse();
    assertThat(TextSanitizer.attributes(exactly).value()).isEqualTo(exactly);
  }

  @Test
  void attributesKeepAtMostSixtyFourEntriesInTotal() {
    ObjectNode raw = JSON.createObjectNode();
    for (int i = 0; i < 40; i++) {
      raw.put("key" + i, i);
    }
    ArrayNode list = raw.putArray("list");
    for (int i = 0; i < 40; i++) {
      list.add(i);
    }
    raw.put("after", "dropped");
    TextSanitizer.Attributes attributes = TextSanitizer.attributes(raw);

    assertThat(attributes.truncated()).isTrue();
    assertThat(attributes.value().has("after")).isFalse();
    assertThat(attributes.value().size()).isEqualTo(41);
    assertThat(attributes.value().path("list")).hasSize(23);

    ObjectNode exact = JSON.createObjectNode();
    for (int i = 0; i < 64; i++) {
      exact.put("key" + i, i);
    }
    assertThat(TextSanitizer.attributes(exact).truncated()).isFalse();
    exact.put("one-more", 1);
    assertThat(TextSanitizer.attributes(exact).truncated()).isTrue();
    assertThat(TextSanitizer.attributes(exact).value().size()).isEqualTo(64);

    ObjectNode listAtTheEnd = JSON.createObjectNode();
    ArrayNode many = listAtTheEnd.putArray("list");
    for (int i = 0; i < 64; i++) {
      many.add(i);
    }
    TextSanitizer.Attributes cut = TextSanitizer.attributes(listAtTheEnd);
    assertThat(cut.value().path("list")).hasSize(63);
    assertThat(cut.truncated()).as("a list that was cut with nothing behind it").isTrue();
  }

  @Test
  void attributeKeysAndStringValuesAreCleanedAndOddInputsAreHandled() {
    JsonNode raw =
        JSON.readTree(
            "{\"ke\\ny\":\"va\\tlue\",\"tags\":[\"copy\"],\"nested\":{\"tags\":[\"kept\"]},"
                + "\"\\u0000\":\"no key left\",\"dup\\u200b\":1,\"dup \":2,\"nothing\":null,"
                + "\"long\":\""
                + "v".repeat(300)
                + "\"}");
    TextSanitizer.Attributes attributes = TextSanitizer.attributes(raw);

    assertThat(attributes.value().propertyNames())
        .containsExactly("ke y", "nested", "dup", "nothing", "long");
    assertThat(attributes.value().path("ke y").asString()).isEqualTo("va lue");
    assertThat(attributes.value().path("nested").toString()).isEqualTo("{\"tags\":[\"kept\"]}");
    assertThat(attributes.value().path("dup").asInt()).isEqualTo(1);
    assertThat(attributes.value().path("nothing").isNull()).isTrue();
    assertThat(attributes.value().path("long").asString()).isEqualTo("v".repeat(200) + CUT);
    assertThat(attributes.truncated()).isTrue();

    assertThat(TextSanitizer.attributes(null).value().isEmpty()).isTrue();
    assertThat(TextSanitizer.attributes(JSON.readTree("[1,2]")).value().isEmpty()).isTrue();
    assertThat(TextSanitizer.attributes(JSON.readTree("\"text\"")).truncated()).isFalse();
  }
}
