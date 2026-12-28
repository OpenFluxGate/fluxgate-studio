package org.fluxgate.studio.mcp.ops;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fluxgate.studio.mcp.context.Caller;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

/** The one line per tool call, and what never gets into it. */
@ExtendWith(OutputCaptureExtension.class)
class ToolCallLogTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Caller CALLER =
      new Caller("subject-1", "client-1", Set.of("studio.read"), Instant.EPOCH);

  private static ToolCallLog.Entry entry(
      Caller caller, Integer status, List<String> declared, Map<String, Object> args) {
    return new ToolCallLog.Entry(
        "fluxgate_get_rule", caller, "modern", "ok", status, 12, 345, declared, args);
  }

  @Test
  void theLineHoldsThePairsInAFixedOrder() {
    Map<String, Object> arguments = new LinkedHashMap<>();
    arguments.put("ruleId", "checkout-api-per-user");
    arguments.put("includeAttributes", true);
    arguments.put("limit", 20);
    List<String> declared = List.of("ruleSetId", "ruleId", "limit", "includeAttributes");

    assertThat(ToolCallLog.line(entry(CALLER, 200, declared, arguments)))
        .isEqualTo(
            "tool=fluxgate_get_rule subject=\"subject-1\" client=\"client-1\" generation=modern"
                + " outcome=ok upstreamStatus=200 durationMs=12 resultBytes=345"
                + " arguments={includeAttributes=true, limit=20, ruleId=\"checkout-api-per-user\"}");
  }

  @Test
  void theUpstreamStatusIsLeftOutWhenThereWasNoAnswerAndAMissingIdentityIsNamed() {
    assertThat(ToolCallLog.line(entry(null, null, List.of(), null)))
        .isEqualTo(
            "tool=fluxgate_get_rule subject=none client=none generation=modern outcome=ok"
                + " durationMs=12 resultBytes=345 arguments={}");
    Caller withoutClient = new Caller("subject-2", null, Set.of(), Instant.EPOCH);
    assertThat(ToolCallLog.line(entry(withoutClient, null, List.of("ruleId"), Map.of())))
        .contains("subject=\"subject-2\" client=none ");
  }

  @Test
  void valuesAreCleanedAndCutSoThatALongValueNeverAppearsInFull() {
    String longValue = "long-" + "v".repeat(300);
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("ruleSetId", longValue);
    arguments.put("text", "line one\nline two \"quoted\" tool=forged outcome=ok");
    arguments.put("number", BigInteger.TEN.pow(200));
    arguments.put("list", List.of(longValue));
    arguments.put("object", Map.of("inner", longValue));
    arguments.put("nothing", null);

    String line = ToolCallLog.line(entry(CALLER, null, List.copyOf(arguments.keySet()), arguments));

    assertThat(line).doesNotContain(longValue).doesNotContain("\n").doesNotContain("v".repeat(65));
    assertThat(line).contains("ruleSetId=\"long-" + "v".repeat(59) + "\u2026\"");
    assertThat(line)
        .contains(
            "text=\"line one line two \\u0022quoted\\u0022 tool\\u003dforged outcome\\u003dok\"");
    assertThat(line).contains("number=1" + "0".repeat(63) + "\u2026");
    assertThat(line).contains("list=array", "object=object", "nothing=null");
  }

  @Test
  void ofArgumentsThatTheToolDoesNotDeclareOnlyTheNumberIsWritten() {
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("ruleId", "r-1");
    arguments.put("outcome", "forged");
    arguments.put("x subject", "forged");
    arguments.put("odd\"\nname=", "forged");
    arguments.put(null, "forged");

    String line = ToolCallLog.line(entry(CALLER, null, List.of("limit", "ruleId"), arguments));

    assertThat(line).endsWith(" arguments={ruleId=\"r-1\", unknown=4}").doesNotContain("forged");
    assertThat(ToolCallLog.line(entry(CALLER, null, List.of(), arguments)))
        .endsWith(" arguments={unknown=5}");
  }

  @Test
  void oneExpressionReadsEveryPairOfALineBack() {
    Caller odd = new Caller("a\" outcome=\"b\\", "none", Set.of(), Instant.EPOCH);
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("ruleSetId", "x, limit=1} tool=\"y\"");
    arguments.put("limit", 20);
    arguments.put("made up", "z");
    String line =
        ToolCallLog.line(entry(odd, 200, List.of("ruleSetId", "limit", "ruleId"), arguments));

    Map<String, String> pairs = new LinkedHashMap<>();
    Matcher pair = Pattern.compile("(\\w+)=(\"[^\"]*\"|[^\\s\",{}]+)").matcher(line);
    while (pair.find()) {
      assertThat(pairs.put(pair.group(1), pair.group(2))).as(pair.group(1)).isNull();
    }

    assertThat(pairs.keySet())
        .containsExactly(
            "tool",
            "subject",
            "client",
            "generation",
            "outcome",
            "upstreamStatus",
            "durationMs",
            "resultBytes",
            "limit",
            "ruleSetId",
            "unknown");
    assertThat(pairs)
        .containsEntry("tool", "fluxgate_get_rule")
        .containsEntry("client", "\"none\"")
        .containsEntry("outcome", "ok")
        .containsEntry("limit", "20")
        .containsEntry("unknown", "1");
    assertThat(JSON.readTree(pairs.get("subject")).asString()).isEqualTo(odd.subject());
    assertThat(JSON.readTree(pairs.get("ruleSetId")).asString())
        .isEqualTo(arguments.get("ruleSetId"));
  }

  @Test
  void anIdentityFromATokenCannotBreakTheLine() {
    Caller odd =
        new Caller("sub\nject \"x\" " + "s".repeat(300), "cli\tent", Set.of(), Instant.EPOCH);
    String line = ToolCallLog.line(entry(odd, null, List.of(), Map.of()));
    assertThat(line).doesNotContain("\n").doesNotContain("\t").doesNotContain("s".repeat(129));
    assertThat(line)
        .contains("subject=\"sub ject \\u0022x\\u0022 sss", "s\u2026\" client=\"cli ent\"");
  }

  @Test
  void theLineIsWrittenAtInfoOnTheLoggerOfTheCallLog(CapturedOutput output) {
    new ToolCallLog().record(entry(CALLER, 200, List.of("ruleId"), Map.of("ruleId", "r-1")));
    assertThat(output.getAll())
        .contains("INFO")
        .contains("ToolCallLog")
        .contains("tool=fluxgate_get_rule subject=\"subject-1\"");
  }

  @Test
  void aCallWithoutAToolShowsTheAskedNameAsAValueAndNeverAsTheTool(CapturedOutput output) {
    new ToolCallLog().recordUnknownTool("no_such\"\ntool outcome=ok", CALLER, "legacy");
    assertThat(output.getAll().lines().map(line -> line.substring(line.indexOf("tool="))))
        .containsExactly(
            "tool=unknown subject=\"subject-1\" client=\"client-1\" generation=legacy"
                + " outcome=unknown_tool durationMs=0 resultBytes=0"
                + " arguments={name=\"no_such\\u0022 tool outcome\\u003dok\"}");
  }

  @Test
  void aFailureWhileWritingNeverFailsTheCall(CapturedOutput output) {
    List<String> noNames = null;
    new ToolCallLog().record(entry(CALLER, 200, noNames, Map.of("ruleId", "r-1")));
    assertThat(output.getAll()).contains("A tool call could not be written to the call log");
  }
}
