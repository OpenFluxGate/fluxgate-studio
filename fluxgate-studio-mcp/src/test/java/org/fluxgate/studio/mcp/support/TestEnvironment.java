package org.fluxgate.studio.mcp.support;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

/**
 * What every test application shares. One stub issuer and one stub Admin API run for the whole test
 * run. Their addresses and the client secret reach the application the way a deployment passes
 * them, as the environment names that the application file maps, and in front of the environment of
 * the machine, so that no variable of the machine takes part. A test class can still override any
 * property of the application with its own test properties, because these name the property and not
 * the variable. The limit of tool calls per minute is set far above what any test needs, so that
 * only the tests of the limit itself ever meet it. The time limit and the size limit for answers of
 * the Admin API are small, so that the tests of these limits are quick. Every test application
 * listens on the loopback address only. A server that listens on every address and asks for a free
 * port can be given a port that another program on the same machine already holds on the loopback
 * address. The tests would then talk to that other program.
 */
public final class TestEnvironment {

  /** The public address of the endpoint. It differs from the real listen address on purpose. */
  public static final String PUBLIC_URL = "https://mcp.fluxgate.test/mcp";

  public static final String RESOURCE_METADATA_URL =
      "https://mcp.fluxgate.test/.well-known/oauth-protected-resource/mcp";
  public static final String REQUIRED_SCOPE = "studio.read";

  /** The address of the console. With it the server has all of its tools. */
  public static final String CONSOLE_URL = "https://studio.fluxgate.test";

  /** The only address that the test applications and the stub servers listen on. */
  public static final String LISTEN_ADDRESS = "127.0.0.1";

  /** Time limit for one call to the stub Admin API in the test applications. */
  public static final int UPSTREAM_TIMEOUT_MILLIS = 3000;

  /** Size limit for one answer of the stub Admin API in the test applications. */
  public static final int UPSTREAM_MAX_RESPONSE_BYTES = 65536;

  private static final StubIssuer ISSUER =
      StubIssuer.start(List.of(PUBLIC_URL, StubIssuer.CLIENT_ID));
  private static final StubAdminApi ADMIN_API = StubAdminApi.start();

  private TestEnvironment() {}

  public static StubIssuer issuer() {
    return ISSUER;
  }

  public static StubAdminApi adminApi() {
    return ADMIN_API;
  }

  /** Hands the addresses of the stub issuer to an application before it starts. */
  public static final class Initializer
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext context) {
      Map<String, Object> values = new LinkedHashMap<>();
      values.put("STUDIO_MCP_PUBLIC_URL", PUBLIC_URL);
      values.put("KEYCLOAK_ISSUER_URI", ISSUER.issuer());
      values.put("STUDIO_MCP_CLIENT_SECRET", ISSUER.clientSecret());
      values.put("STUDIO_MCP_REQUIRED_SCOPE", REQUIRED_SCOPE);
      values.put("STUDIO_ADMIN_API_URL", ADMIN_API.baseUrl());
      values.put("STUDIO_CONSOLE_URL", CONSOLE_URL);
      values.put("STUDIO_MCP_UPSTREAM_TIMEOUT", UPSTREAM_TIMEOUT_MILLIS + "ms");
      values.put("STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES", UPSTREAM_MAX_RESPONSE_BYTES);
      values.put("STUDIO_MCP_CALLS_PER_MINUTE", 1_000_000);
      values.put("server.address", LISTEN_ADDRESS);
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(new MapPropertySource("testEnvironment", values));
    }
  }
}
