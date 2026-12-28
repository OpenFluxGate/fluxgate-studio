package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.node.ObjectNode;

/**
 * The firewall refuses a header value with a control character at the moment something reads it.
 * The transport for older revisions has to leave that refusal alone, because its message is the
 * text of the sender.
 */
@StudioMcpHttpTest
@ExtendWith(OutputCaptureExtension.class)
class LegacyRefusedHeaderHttpTest {

  private static final String WORD = "SENDERWORD";

  @LocalServerPort private int port;

  @ParameterizedTest(name = "{0}, notification {1}")
  @CsvSource({
    "Mcp-Name, false",
    "Mcp-Name, true",
    "Mcp-Method, false",
    "Mcp-Method, true",
    "MCP-Protocol-Version, false",
    "MCP-Protocol-Version, true"
  })
  void aRefusedHeaderIsAnswered400AndNotWritten(
      String header, boolean notification, CapturedOutput output) {
    String token = TestEnvironment.issuer().mint("legacy-refused-header");
    Map<String, String> headers = LegacyTestClient.headers(token, LegacyTestClient.REVISION);
    headers.put(header, "a\u0085" + WORD);
    ObjectNode call = LegacyTestClient.callRequest(ProbeToolConfiguration.PROBE_TOOL, null);
    if (notification) {
      call.remove("id");
    }
    int calls = ProbeToolConfiguration.calls();

    int status =
        new LegacyTestClient(port).modern().raw("POST", "/mcp", headers, call.toString()).status();

    assertThat(status).isEqualTo(400);
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(calls);
    assertThat(output.getAll()).doesNotContain(WORD).doesNotContain("failed to");
  }
}
