package org.fluxgate.studio.mcp.config;

import java.net.URI;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Writes one line at start for each address that AI apps use over plain http on another machine.
 * That is the address of this server and the one where the apps sign in. The server starts all the
 * same. The addresses that only this server calls are not looked at, because they are plain http in
 * every network of containers.
 */
@Component
final class PlainHttpWarning implements ApplicationRunner {

  private static final Pattern THIS_MACHINE =
      Pattern.compile("(.+\\.)?localhost|127(\\.\\d{1,3}){3}|\\[::1]", Pattern.CASE_INSENSITIVE);

  private static final Logger log = LoggerFactory.getLogger(PlainHttpWarning.class);

  private final StudioMcpProperties properties;

  PlainHttpWarning(StudioMcpProperties properties) {
    this.properties = properties;
  }

  @Override
  public void run(ApplicationArguments arguments) {
    if (crossesTheNetwork(properties.publicUrl())) {
      log.warn(
          "fluxgate.studio.mcp.public-url (environment variable STUDIO_MCP_PUBLIC_URL) is plain"
              + " http and not on this machine, so the tokens of the users cross the network in"
              + " clear text. Clients should reach this server over https");
    }
    if (crossesTheNetwork(properties.issuerUri())) {
      log.warn(
          "fluxgate.studio.mcp.issuer-uri (environment variable KEYCLOAK_ISSUER_URI) is plain"
              + " http and not on this machine, so passwords and tokens cross the network in clear"
              + " text. AI apps sign in at this address, and some of them, such as Claude Code,"
              + " refuse to do that without https");
    }
  }

  static boolean crossesTheNetwork(String address) {
    URI uri = URI.create(address);
    return "http".equalsIgnoreCase(uri.getScheme())
        && !THIS_MACHINE.matcher(uri.getHost()).matches();
  }
}
