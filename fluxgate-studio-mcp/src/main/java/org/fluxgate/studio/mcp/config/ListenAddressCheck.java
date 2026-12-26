package org.fluxgate.studio.mcp.config;

import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.stereotype.Component;

/**
 * Stops the start when the address or the port of the web server is set but empty. An empty
 * variable wins over the default of the settings file, and the web server would then listen on
 * every address of the machine, or on another port than the documented one. A port that does not
 * exist is refused here as well, because the framework would answer it with a long stack trace, or
 * for a negative one with a server that listens nowhere.
 */
@Component
final class ListenAddressCheck {

  private static final int HIGHEST_PORT = 65535;

  ListenAddressCheck(ServerProperties server) {
    if (server.getAddress() == null) {
      throw invalid(
          "server.address",
          "",
          "The environment variable SERVER_ADDRESS must not be empty. The value 0.0.0.0 stands for"
              + " every address of this machine.");
    }
    Integer port = server.getPort();
    if (port == null) {
      throw invalid("server.port", "", "The environment variable SERVER_PORT must not be empty.");
    }
    if (port < 0 || port > HIGHEST_PORT) {
      throw invalid(
          "server.port",
          port,
          "The environment variable SERVER_PORT must be a port, 65535 at most. The value 0 stands"
              + " for any free port.");
    }
  }

  private static InvalidConfigurationPropertyValueException invalid(
      String property, Object value, String reason) {
    return new InvalidConfigurationPropertyValueException(property, value, reason);
  }
}
