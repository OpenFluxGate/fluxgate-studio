package org.fluxgate.studio.mcp.upstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.fluxgate.studio.mcp.tool.ToolErrorCode;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The readers for single fields of an upstream answer. A field that is missing or has another type
 * than expected is a failure of the Admin API with the fixed sentence, never a null pointer.
 */
@ExtendWith(OutputCaptureExtension.class)
class UpstreamJsonTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static JsonNode json(String text) {
    return JSON.readTree(text);
  }

  private static void assertFails(ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            ToolFailure.class,
            failure -> {
              assertThat(failure.code()).isEqualTo(ToolErrorCode.BACKEND_ERROR);
              assertThat(failure.getMessage())
                  .isEqualTo("The Studio Admin API failed to answer the request.");
            });
  }

  @Test
  void theAnswerItselfMustHaveTheExpectedKind() {
    assertThat(UpstreamJson.rootObject(json("{\"a\":1}"), "answer").path("a").asInt()).isEqualTo(1);
    assertThat(UpstreamJson.rootArray(json("[1,2]"), "answer")).hasSize(2);
    assertFails(() -> UpstreamJson.rootObject(json("[]"), "answer"));
    assertFails(() -> UpstreamJson.rootObject(json("null"), "answer"));
    assertFails(() -> UpstreamJson.rootObject(null, "answer"));
    assertFails(() -> UpstreamJson.rootArray(json("{}"), "answer"));
    assertFails(() -> UpstreamJson.rootArray(json("\"text\""), "answer"));
    assertFails(() -> UpstreamJson.rootArray(null, "answer"));
  }

  @Test
  void aRequiredFieldMustBeThereWithItsType() {
    JsonNode node =
        json(
            "{\"text\":\"value\",\"count\":7,\"rate\":0.25,\"whole\":3,\"flag\":false,"
                + "\"list\":[\"a\",\"b\"],\"object\":{\"k\":1},\"nothing\":null}");

    assertThat(UpstreamJson.text(node, "text")).isEqualTo("value");
    assertThat(UpstreamJson.integer(node, "count")).isEqualTo(7L);
    assertThat(UpstreamJson.number(node, "rate")).isEqualTo(0.25);
    assertThat(UpstreamJson.number(node, "whole")).isEqualTo(3.0);
    assertThat(UpstreamJson.bool(node, "flag")).isFalse();
    assertThat(UpstreamJson.array(node, "list")).hasSize(2);
    assertThat(UpstreamJson.object(node, "object").path("k").asInt()).isEqualTo(1);
    assertThat(UpstreamJson.texts(node, "list")).containsExactly("a", "b");

    for (String missing : new String[] {"absent", "nothing"}) {
      assertFails(() -> UpstreamJson.text(node, missing));
      assertFails(() -> UpstreamJson.integer(node, missing));
      assertFails(() -> UpstreamJson.number(node, missing));
      assertFails(() -> UpstreamJson.bool(node, missing));
      assertFails(() -> UpstreamJson.array(node, missing));
      assertFails(() -> UpstreamJson.object(node, missing));
      assertFails(() -> UpstreamJson.texts(node, missing));
      assertFails(() -> UpstreamJson.timeOfEpochMillis(node, missing));
      assertFails(() -> UpstreamJson.timeOfIso(node, missing));
    }
    assertFails(() -> UpstreamJson.text(node, "count"));
    assertFails(() -> UpstreamJson.integer(node, "text"));
    assertFails(() -> UpstreamJson.integer(node, "rate"));
    assertFails(() -> UpstreamJson.number(node, "text"));
    assertFails(() -> UpstreamJson.bool(node, "text"));
    assertFails(() -> UpstreamJson.array(node, "object"));
    assertFails(() -> UpstreamJson.object(node, "list"));
    assertFails(() -> UpstreamJson.texts(json("{\"list\":[\"a\",1]}"), "list"));
    assertFails(() -> UpstreamJson.texts(json("{\"list\":[\"a\",null]}"), "list"));
  }

  @Test
  void aParentThatIsNoObjectIsAFailureToo() {
    assertFails(() -> UpstreamJson.text(json("[]"), "field"));
    assertFails(() -> UpstreamJson.optionalText(json("\"text\""), "field"));
    assertFails(() -> UpstreamJson.integer(null, "field"));
    assertFails(() -> UpstreamJson.optionalObject(json("5"), "field"));
  }

  @Test
  void anOptionalFieldMayBeMissingOrNullButNotOfAnotherType() {
    JsonNode node = json("{\"text\":\"value\",\"count\":7,\"object\":{},\"nothing\":null}");

    assertThat(UpstreamJson.optionalText(node, "text")).isEqualTo("value");
    assertThat(UpstreamJson.optionalText(node, "absent")).isNull();
    assertThat(UpstreamJson.optionalText(node, "nothing")).isNull();
    assertThat(UpstreamJson.optionalInteger(node, "count")).isEqualTo(7L);
    assertThat(UpstreamJson.optionalInteger(node, "absent")).isNull();
    assertThat(UpstreamJson.optionalInteger(node, "nothing")).isNull();
    assertThat(UpstreamJson.optionalObject(node, "object")).isNotNull();
    assertThat(UpstreamJson.optionalObject(node, "absent")).isNull();
    assertThat(UpstreamJson.optionalObject(node, "nothing")).isNull();
    assertThat(UpstreamJson.optionalTimeOfEpochMillis(node, "nothing")).isNull();

    assertFails(() -> UpstreamJson.optionalText(node, "count"));
    assertFails(() -> UpstreamJson.optionalInteger(node, "text"));
    assertFails(() -> UpstreamJson.optionalObject(node, "text"));
  }

  @Test
  void anOptionalBooleanKeepsTheDifferenceBetweenFalseAndNotSent() {
    JsonNode node = json("{\"on\":true,\"off\":false,\"text\":\"true\",\"nothing\":null}");

    assertThat(UpstreamJson.optionalBool(node, "on")).isTrue();
    assertThat(UpstreamJson.optionalBool(node, "off")).isFalse();
    assertThat(UpstreamJson.optionalBool(node, "absent")).isNull();
    assertThat(UpstreamJson.optionalBool(node, "nothing")).isNull();
    assertFails(() -> UpstreamJson.optionalBool(node, "text"));
  }

  @Test
  void anEmptyTextCanCountAsNotSent() {
    JsonNode node =
        json("{\"text\":\"value\",\"blank\":\" \",\"empty\":\"\",\"count\":7,\"nothing\":null}");

    assertThat(UpstreamJson.nonEmptyText(node, "text")).isEqualTo("value");
    assertThat(UpstreamJson.nonEmptyText(node, "blank")).isEqualTo(" ");
    assertThat(UpstreamJson.nonEmptyText(node, "empty")).isNull();
    assertThat(UpstreamJson.nonEmptyText(node, "absent")).isNull();
    assertThat(UpstreamJson.nonEmptyText(node, "nothing")).isNull();
    assertFails(() -> UpstreamJson.nonEmptyText(node, "count"));
  }

  @Test
  void aListHasElementsOfOneTypeOnly() {
    JsonNode node =
        json(
            "{\"numbers\":[3,0,9223372036854775807],\"none\":[],\"nothing\":null,"
                + "\"fraction\":[1,1.5],\"text\":[1,\"2\"],\"gap\":[1,null],"
                + "\"wide\":[9223372036854775808],\"one\":7,\"texts\":[\"a\",\"b\"]}");

    assertThat(UpstreamJson.integers(node, "numbers")).containsExactly(3L, 0L, Long.MAX_VALUE);
    assertThat(UpstreamJson.integers(node, "none")).isEmpty();
    for (String unusable :
        new String[] {"fraction", "text", "gap", "wide", "one", "texts", "absent", "nothing"}) {
      assertFails(() -> UpstreamJson.integers(node, unusable));
    }

    assertThat(UpstreamJson.optionalTexts(node, "texts")).containsExactly("a", "b");
    assertThat(UpstreamJson.optionalTexts(node, "absent")).isEmpty();
    assertThat(UpstreamJson.optionalTexts(node, "nothing")).isEmpty();
    assertFails(() -> UpstreamJson.optionalTexts(node, "text"));
    assertFails(() -> UpstreamJson.optionalTexts(node, "one"));
  }

  @Test
  void aWholeNumberIsReadWithoutNarrowing() {
    assertThat(UpstreamJson.integer(json("{\"n\":9223372036854775807}"), "n"))
        .isEqualTo(Long.MAX_VALUE);
    assertThat(UpstreamJson.integer(json("{\"n\":-9223372036854775808}"), "n"))
        .isEqualTo(Long.MIN_VALUE);
    assertFails(() -> UpstreamJson.integer(json("{\"n\":9223372036854775808}"), "n"));
    assertFails(() -> UpstreamJson.integer(json("{\"n\":18446744073709551621}"), "n"));
    assertFails(() -> UpstreamJson.integer(json("{\"n\":1.5}"), "n"));
    assertFails(() -> UpstreamJson.integer(json("{\"n\":\"5\"}"), "n"));
    assertFails(() -> UpstreamJson.integer(json("{\"n\":true}"), "n"));
  }

  @Test
  void timesComeOutInTheOneOutputForm() {
    JsonNode node =
        json(
            "{\"millis\":1798183077848,\"zero\":0,\"iso\":\"2026-12-25T07:21:03.142082842Z\","
                + "\"plain\":\"2026-12-25T07:21:03Z\",\"bad\":\"yesterday\","
                + "\"far\":9223372036854775807,\"farIso\":\"+12345-01-01T00:00:00Z\","
                + "\"text\":\"1798183077848\"}");

    assertThat(UpstreamJson.timeOfEpochMillis(node, "millis"))
        .isEqualTo("2026-12-25T07:17:57.848Z");
    assertThat(UpstreamJson.timeOfEpochMillis(node, "zero")).isEqualTo("1970-01-01T00:00:00.000Z");
    assertThat(UpstreamJson.optionalTimeOfEpochMillis(node, "millis"))
        .isEqualTo("2026-12-25T07:17:57.848Z");
    assertThat(UpstreamJson.optionalTimeOfEpochMillis(node, "absent")).isNull();
    assertThat(UpstreamJson.timeOfIso(node, "iso")).isEqualTo("2026-12-25T07:21:03.142Z");
    assertThat(UpstreamJson.timeOfIso(node, "plain")).isEqualTo("2026-12-25T07:21:03.000Z");

    assertFails(() -> UpstreamJson.timeOfIso(node, "bad"));
    assertFails(() -> UpstreamJson.timeOfIso(node, "millis"));
    assertFails(() -> UpstreamJson.timeOfIso(node, "farIso"));
    assertFails(() -> UpstreamJson.timeOfEpochMillis(node, "far"));
    assertFails(() -> UpstreamJson.optionalTimeOfEpochMillis(node, "far"));
    assertFails(() -> UpstreamJson.timeOfEpochMillis(node, "text"));
    assertFails(() -> UpstreamJson.timeOfEpochMillis(node, "iso"));
  }

  @Test
  void onlyTheNameOfAFieldIsLoggedNeverAValue(CapturedOutput output) {
    JsonNode node = json("{\"secretField\":\"value-that-stays-inside-4417\"}");

    assertFails(() -> UpstreamJson.integer(node, "secretField"));

    assertThat(output.getAll())
        .contains("An answer of the Admin API has no usable field secretField")
        .doesNotContain("value-that-stays-inside-4417");
  }
}
