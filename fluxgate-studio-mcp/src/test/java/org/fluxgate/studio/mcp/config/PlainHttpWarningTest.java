package org.fluxgate.studio.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * An application whose own address and whose address for the sign in are plain http on other
 * machines. It is started for this class, so that its start is part of the captured output.
 */
@StudioMcpHttpTest
@TestPropertySource(
    properties = {
      "fluxgate.studio.mcp.public-url=http://mcp.fluxgate.test/mcp",
      "fluxgate.studio.mcp.issuer-uri=http://sso.fluxgate.test/realms/fluxgate"
    })
@ExtendWith(OutputCaptureExtension.class)
class PlainHttpWarningTest {

  @Test
  void theStartNamesTheTwoAddressesThatAppsUseAndNoOther(CapturedOutput output) {
    List<String> lines =
        output
            .getAll()
            .lines()
            .filter(line -> line.contains("is plain http and not on this machine"))
            .toList();

    assertThat(lines)
        .hasSize(2)
        .allSatisfy(line -> assertThat(line).contains(" WARN ").doesNotContain("fluxgate.test"));
    assertThat(lines.get(0))
        .contains("fluxgate.studio.mcp.public-url (environment variable STUDIO_MCP_PUBLIC_URL)")
        .contains("clear text");
    assertThat(lines.get(1))
        .contains("fluxgate.studio.mcp.issuer-uri (environment variable KEYCLOAK_ISSUER_URI)")
        .contains("clear text")
        .contains("AI apps sign in at this address");
  }

  @Test
  void onlyPlainHttpToAnotherMachineIsWorthAWarning() {
    for (String address :
        List.of(
            "http://mcp.example.com/mcp",
            "HTTP://mcp.example.com/mcp",
            "http://192.168.0.7:8091/mcp",
            "http://localhost.example.com/mcp",
            "http://notlocalhost/mcp",
            "http://keycloak:8080/realms/fluxgate",
            "http://127.example.com/mcp")) {
      assertThat(PlainHttpWarning.crossesTheNetwork(address)).as(address).isTrue();
    }
    for (String address :
        List.of(
            "https://mcp.example.com/mcp",
            "http://localhost:8091/mcp",
            "http://LOCALHOST/mcp",
            "http://keycloak.localhost:8080/realms/fluxgate",
            "http://127.0.0.1:8091/mcp",
            "http://127.1.2.3/mcp",
            "http://[::1]:8091/mcp")) {
      assertThat(PlainHttpWarning.crossesTheNetwork(address)).as(address).isFalse();
    }
  }
}
