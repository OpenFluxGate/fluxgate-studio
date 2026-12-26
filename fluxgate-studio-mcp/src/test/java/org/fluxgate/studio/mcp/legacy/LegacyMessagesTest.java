package org.fluxgate.studio.mcp.legacy;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.legacy.LegacyMessages.Message;
import org.fluxgate.studio.mcp.legacy.LegacyMessages.Notification;
import org.fluxgate.studio.mcp.legacy.LegacyMessages.Request;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * The reader of messages of older protocol revisions without a server around it. It decides what a
 * body is, refuses what is no message with a fixed sentence, and builds the params that the
 * protocol library gets.
 */
class LegacyMessagesTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final List<String> SERVED = List.of("2025-03-26", "2025-06-18", "2025-11-25");
  private static final String PING = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";
  private static final int PARSE_ERROR = -32700;
  private static final int INVALID_REQUEST = -32600;
  private static final int INVALID_PARAMS = -32602;

  private static Message parse(String body) {
    return LegacyMessages.parse(JSON, body.getBytes(UTF_8));
  }

  private static LegacyRefusal refusalOf(String body) {
    return refusalOf(body.getBytes(UTF_8));
  }

  private static LegacyRefusal refusalOf(byte[] body) {
    return catchThrowableOfType(LegacyRefusal.class, () -> LegacyMessages.parse(JSON, body));
  }

  private static Request request(String method, String params) {
    String body =
        "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\""
            + method
            + "\""
            + (params == null ? "" : ",\"params\":" + params)
            + "}";
    return (Request) parse(body);
  }

  private static Object libraryParams(String method, String params) {
    return LegacyMessages.libraryParams(JSON, request(method, params), SERVED);
  }

  private static LegacyRefusal paramsRefusalOf(String method, String params) {
    return catchThrowableOfType(LegacyRefusal.class, () -> libraryParams(method, params));
  }

  private static void assertRefusal(
      LegacyRefusal refusal, int status, int code, String sentence, String id) {
    assertThat(refusal).as("a refusal").isNotNull();
    assertThat(refusal.status()).isEqualTo(status);
    assertThat(refusal.code()).isEqualTo(code);
    assertThat(refusal.getMessage()).isEqualTo(sentence);
    assertThat(refusal.id() == null ? null : refusal.id().toString()).isEqualTo(id);
    assertThat(refusal.getStackTrace()).as("a refusal is an answer, not a failure").isEmpty();
    assertThat(refusal.getCause()).isNull();
  }

  @Test
  void aRequestKeepsItsIdItsMethodAndItsParams() {
    Request request =
        (Request)
            parse(
                "{\"jsonrpc\":\"2.0\",\"id\":\"a-1\",\"method\":\"tools/call\","
                    + "\"params\":{\"name\":\"t\"},\"unknown\":true}");

    assertThat(request.id().asString()).isEqualTo("a-1");
    assertThat(request.method()).isEqualTo("tools/call");
    assertThat(request.params().toString()).isEqualTo("{\"name\":\"t\"}");
    assertThat(((Request) parse("{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"ping\"}")).params())
        .isNull();
    assertThat(
            ((Request) parse("{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"ping\",\"params\":null}"))
                .params())
        .isNull();
    assertThat(
            ((Request)
                    parse("{\"jsonrpc\":\"2.0\",\"id\":18446744073709551621,\"method\":\"ping\"}"))
                .id()
                .bigIntegerValue())
        .isEqualTo(new BigInteger("18446744073709551621"));
  }

  @Test
  void aMessageWithoutAnIdIsANotification() {
    Message message =
        parse("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\",\"params\":{}}");

    assertThat(message).isInstanceOf(Notification.class);
    Notification notification = (Notification) message;
    assertThat(notification.method()).isEqualTo("notifications/initialized");
    assertThat(notification.params().isEmpty()).isTrue();
    assertThat(((Notification) parse("{\"jsonrpc\":\"2.0\",\"method\":\"x\"}")).params()).isNull();
  }

  @Test
  void whatIsNotOneJsonDocumentIsAParseError() {
    for (String body :
        List.of("", "  ", "{", "nonsense", PING + " x", PING + PING, PING + "[]", "{\"a\":}")) {
      assertRefusal(refusalOf(body), 400, PARSE_ERROR, LegacyRefusal.PARSE_ERROR, null);
    }
    String deep = "[".repeat(5_000) + "]".repeat(5_000);
    assertRefusal(refusalOf(deep), 400, PARSE_ERROR, LegacyRefusal.PARSE_ERROR, null);
  }

  @ParameterizedTest
  @ValueSource(strings = {"UTF-16LE", "UTF-16BE", "UTF-16", "UTF-32LE", "UTF-32BE"})
  void aMessageInAnotherEncodingThanUtf8IsAParseError(String charset) {
    byte[] body = PING.getBytes(Charset.forName(charset));

    assertRefusal(refusalOf(body), 400, PARSE_ERROR, LegacyRefusal.PARSE_ERROR, null);
  }

  @Test
  void bytesThatAreNoUtf8AreAParseError() {
    for (byte[] odd :
        List.of(
            new byte[] {(byte) 0xff, (byte) 0xfe},
            new byte[] {(byte) 0xc0, (byte) 0xaf},
            new byte[] {(byte) 0xed, (byte) 0xa0, (byte) 0x80},
            new byte[] {(byte) 0xe2, (byte) 0x82})) {
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      body.writeBytes("{\"jsonrpc\":\"2.0\",\"method\":\"ping\",\"id\":\"".getBytes(UTF_8));
      body.writeBytes(odd);
      body.writeBytes("\"}".getBytes(UTF_8));

      assertRefusal(
          refusalOf(body.toByteArray()), 400, PARSE_ERROR, LegacyRefusal.PARSE_ERROR, null);
    }
    assertRefusal(refusalOf("\ufeff" + PING), 400, PARSE_ERROR, LegacyRefusal.PARSE_ERROR, null);
    assertThat(parse(PING)).isInstanceOf(Request.class);
  }

  @Test
  void aBatchIsRefusedAsAWhole() {
    for (String body :
        List.of("[]", "[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}]", "[1]")) {
      assertRefusal(refusalOf(body), 400, INVALID_REQUEST, LegacyRefusal.BATCH, null);
    }
  }

  @Test
  void aResponseIsRefusedBecauseThisServerAsksAClientNothing() {
    for (String body :
        List.of(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":1,\"message\":\"m\"}}",
            "{\"result\":null}")) {
      assertRefusal(refusalOf(body), 400, INVALID_REQUEST, LegacyRefusal.NOT_A_REQUEST, null);
    }
  }

  @Test
  void whatIsNoMessageIsRefusedAndNamesTheIdOnlyWhenItIsUsable() {
    String sentence = LegacyRefusal.INVALID_MESSAGE;
    Map<String, String> withoutId =
        Map.of(
            "\"text\"", "a text",
            "5", "a number",
            "null", "a null",
            "{}", "an empty object",
            "{\"jsonrpc\":\"2.0\",\"id\":1}", "no method",
            "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"}", "a null id",
            "{\"jsonrpc\":\"2.0\",\"id\":1.5,\"method\":\"ping\"}", "a fraction as id",
            "{\"jsonrpc\":\"2.0\",\"id\":false,\"method\":\"ping\"}", "a boolean as id",
            "{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"ping\"}", "an object as id",
            "{\"jsonrpc\":\"2.0\",\"method\":\"n\",\"params\":[]}", "a notification with a list");
    withoutId.forEach(
        (body, name) -> assertRefusal(refusalOf(body), 400, INVALID_REQUEST, sentence, null));

    Map<String, String> withId =
        Map.of(
            "{\"id\":3,\"method\":\"ping\"}", "no version",
            "{\"jsonrpc\":\"1.0\",\"id\":3,\"method\":\"ping\"}", "another version",
            "{\"jsonrpc\":2.0,\"id\":3,\"method\":\"ping\"}", "the version as a number",
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":5}", "a number as method",
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":null}", "a null method",
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ping\",\"params\":[1]}", "a list as params",
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ping\",\"params\":\"p\"}",
                "a text as params",
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ping\",\"params\":0}",
                "a number as params");
    withId.forEach(
        (body, name) -> assertRefusal(refusalOf(body), 400, INVALID_REQUEST, sentence, "3"));

    assertRefusal(
        refusalOf("{\"jsonrpc\":\"2.0\",\"id\":\"x\\ny\",\"method\":7}"),
        400,
        INVALID_REQUEST,
        sentence,
        "\"x\\ny\"");
  }

  @Test
  void theRevisionInTheRequestMetadataIsFoundWhateverItIs() {
    String key = "io.modelcontextprotocol/protocolVersion";
    for (String revision : List.of("\"2026-07-28\"", "\"2027-01-01\"", "\"\"", "null", "7")) {
      String params = "{\"_meta\":{\"" + key + "\":" + revision + "}}";
      assertThat(LegacyMessages.revisionInMetadata(request("tools/list", params).params()))
          .as("the key alone marks the body")
          .isEqualTo(JSON.readTree(revision));
    }
    for (String params :
        new String[] {
          null,
          "{}",
          "{\"_meta\":null}",
          "{\"_meta\":{}}",
          "{\"_meta\":{\"progressToken\":1}}",
          "{\"_meta\":\"" + key + "\"}",
          "{\"_meta\":[\"" + key + "\"]}",
          "{\"" + key + "\":\"2026-07-28\"}",
          "{\"arguments\":{\"_meta\":{\"" + key + "\":\"2026-07-28\"}}}"
        }) {
      assertThat(LegacyMessages.revisionInMetadata(request("tools/list", params).params()))
          .as(String.valueOf(params))
          .isNull();
    }
  }

  @Test
  void theHandshakeIsHandedOnWithCleanedTextsInQuotesAndWithoutCapabilities() {
    Object shaped =
        libraryParams(
            "initialize",
            "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"roots\":{\"listChanged\":true},"
                + "\"experimental\":{\"x\\ny\":\"z\"}},\"clientInfo\":{\"name\":\"a\\nb\\u2028c\","
                + "\"title\":\"dropped\",\"version\":\""
                + "9".repeat(80)
                + "\"},\"_meta\":{\"progressToken\":1},\"more\":1}");

    assertThat(shaped)
        .isEqualTo(
            Map.of(
                "protocolVersion",
                "2025-06-18",
                "capabilities",
                Map.of(),
                "clientInfo",
                Map.of("name", "\"a b c\"", "version", "\"" + "9".repeat(64) + "\u2026\"")));

    for (String params :
        List.of(
            "{\"protocolVersion\":\"2025-03-26\"}",
            "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":null,\"clientInfo\":null}",
            "{\"protocolVersion\":\"2025-03-26\",\"clientInfo\":{\"name\":1,\"version\":{}}}")) {
      assertThat(libraryParams("initialize", params))
          .as(params)
          .isEqualTo(
              Map.of(
                  "protocolVersion",
                  "2025-03-26",
                  "capabilities",
                  Map.of(),
                  "clientInfo",
                  Map.of("name", "", "version", "")));
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void aRevisionThatIsNotServedIsHandedOnInQuotesSoThatItNeverEqualsAServedOne() {
    Map<String, String> handedOn =
        Map.of(
            "2024-11-05", "\"2024-11-05\"",
            "2026-07-28", "\"2026-07-28\"",
            "2025-06-18 ", "\"2025-06-18\"",
            "2025-06-18\\n", "\"2025-06-18\"",
            "\\u202e2025-11-25", "\"2025-11-25\"",
            "", "\"\"",
            "one\\ntwo", "\"one two\"",
            "x\\\" client=\\\"y", "\"x\\u0022 client\\u003d\\u0022y\"");
    handedOn.forEach(
        (asked, expected) -> {
          Map<String, Object> shaped =
              (Map<String, Object>)
                  libraryParams("initialize", "{\"protocolVersion\":\"" + asked + "\"}");
          assertThat(shaped.get("protocolVersion")).as(asked).isEqualTo(expected);
          assertThat(SERVED).as(asked).doesNotContain((String) shaped.get("protocolVersion"));
        });

    Map<String, Object> longOne =
        (Map<String, Object>)
            libraryParams("initialize", "{\"protocolVersion\":\"" + "v".repeat(500) + "\"}");
    assertThat(longOne.get("protocolVersion")).isEqualTo("\"" + "v".repeat(64) + "\u2026\"");
    for (String served : SERVED) {
      Map<String, Object> shaped =
          (Map<String, Object>)
              libraryParams("initialize", "{\"protocolVersion\":\"" + served + "\"}");
      assertThat(shaped.get("protocolVersion")).isEqualTo(served);
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void aCallIsHandedOnWithItsNameAndWithItsArgumentsAsTheyCame() {
    Map<String, Object> shaped =
        (Map<String, Object>)
            libraryParams(
                "tools/call",
                "{\"name\":\"some_tool\",\"arguments\":{\"small\":1,\"wide\":4294967301,"
                    + "\"huge\":18446744073709551621,\"fraction\":2.5,\"whole\":2.0,\"nothing\":null,"
                    + "\"list\":[1,\"x\"],\"object\":{\"flag\":true},\"text\":\"a\\nb\"},"
                    + "\"_meta\":{\"progressToken\":1},\"task\":{\"ttl\":5}}");

    assertThat(shaped).containsOnlyKeys("name", "arguments");
    assertThat(shaped.get("name")).isEqualTo("some_tool");
    Map<String, Object> arguments = (Map<String, Object>) shaped.get("arguments");
    assertThat(arguments.keySet())
        .containsExactly(
            "small", "wide", "huge", "fraction", "whole", "nothing", "list", "object", "text");
    assertThat(arguments.get("small")).isEqualTo(1);
    assertThat(arguments.get("wide")).isEqualTo(4294967301L);
    assertThat(arguments.get("huge")).isEqualTo(new BigInteger("18446744073709551621"));
    assertThat(arguments.get("fraction")).isEqualTo(2.5d);
    assertThat(arguments.get("whole")).isEqualTo(2.0d);
    assertThat(arguments).containsEntry("nothing", null);
    assertThat(arguments.get("list")).isEqualTo(List.of(1, "x"));
    assertThat(arguments.get("object")).isEqualTo(Map.of("flag", true));
    assertThat(arguments.get("text")).isEqualTo("a\nb");

    for (String params :
        List.of("{\"name\":\"some_tool\"}", "{\"name\":\"some_tool\",\"arguments\":null}")) {
      assertThat(libraryParams("tools/call", params)).isEqualTo(Map.of("name", "some_tool"));
    }
    assertThat(libraryParams("tools/call", "{\"name\":\"\",\"arguments\":{}}"))
        .isEqualTo(Map.of("name", "", "arguments", Map.of()));
  }

  @Test
  void paramsOfAKnownMethodInTheWrongFormAreRefusedWithTheIdOfTheRequest() {
    Map<String, List<String>> wrong =
        Map.of(
            "initialize",
            List.of(
                "{}",
                "{\"protocolVersion\":1}",
                "{\"protocolVersion\":null}",
                "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":[]}",
                "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":\"c\"}",
                "{\"protocolVersion\":\"2025-06-18\",\"clientInfo\":\"c\"}",
                "{\"protocolVersion\":\"2025-06-18\",\"clientInfo\":[{}]}"),
            "tools/call",
            List.of(
                "{}",
                "{\"name\":1}",
                "{\"name\":null}",
                "{\"name\":{\"a\":1}}",
                "{\"name\":\"t\",\"arguments\":[]}",
                "{\"name\":\"t\",\"arguments\":\"a\"}",
                "{\"name\":\"t\",\"arguments\":1}",
                "{\"name\":\"t\",\"arguments\":false}"));
    wrong.forEach(
        (method, forms) -> {
          for (String params : forms) {
            assertRefusal(
                paramsRefusalOf(method, params),
                200,
                INVALID_PARAMS,
                LegacyRefusal.INVALID_PARAMS,
                "7");
          }
          assertRefusal(
              paramsRefusalOf(method, null),
              200,
              INVALID_PARAMS,
              LegacyRefusal.INVALID_PARAMS,
              "7");
          assertRefusal(
              paramsRefusalOf(method, "null"),
              200,
              INVALID_PARAMS,
              LegacyRefusal.INVALID_PARAMS,
              "7");
        });
  }

  @Test
  void aCursorIsRefusedAndEveryOtherMethodGetsNoParamsAtAll() {
    for (String cursor : List.of("\"next\"", "\"\"", "1", "{}", "[]", "false")) {
      assertRefusal(
          paramsRefusalOf("tools/list", "{\"cursor\":" + cursor + "}"),
          200,
          INVALID_PARAMS,
          LegacyRefusal.UNKNOWN_CURSOR,
          "7");
    }
    for (String params : new String[] {null, "null", "{}", "{\"cursor\":null}", "{\"other\":1}"}) {
      assertThat(libraryParams("tools/list", params)).as(String.valueOf(params)).isNull();
    }
    for (String method : List.of("ping", "resources/list", "unknown", "", "INITIALIZE")) {
      assertThat(libraryParams(method, "{\"anything\":{\"deep\":[1,2,3]}}")).as(method).isNull();
      assertThat(libraryParams(method, null)).as(method).isNull();
    }
  }

  @Test
  void theOtherRefusalsHaveTheirFixedSentenceAndStatus() {
    Request request = request("ping", null);
    assertRefusal(
        LegacyRefusal.unsupportedVersion(request.id()),
        400,
        INVALID_REQUEST,
        "Unsupported MCP-Protocol-Version header",
        "7");
    assertRefusal(
        LegacyRefusal.modernWithoutHeaders(request.id()),
        400,
        -32020,
        "Missing required header: Mcp-Method",
        "7");
    assertRefusal(LegacyRefusal.internalError(request.id()), 200, -32603, "Internal error", "7");
    assertRefusal(
        LegacyRefusal.unsupportedVersion(null),
        400,
        INVALID_REQUEST,
        "Unsupported MCP-Protocol-Version header",
        null);
  }
}
