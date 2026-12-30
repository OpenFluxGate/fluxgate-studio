package org.fluxgate.studio.mcp.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.convert.DurationUnit;

/**
 * Every setting of this server. The values are checked when the application starts. A message from
 * here names the property and the environment variable but never the value. A value that is no
 * number, duration or truth value where one is needed never gets this far, and the report of the
 * framework repeats it. A duration written as a plain number counts as seconds.
 */
@ConfigurationProperties(prefix = "fluxgate.studio.mcp")
public record StudioMcpProperties(
    String publicUrl,
    String resourceMetadataUrl,
    String issuerUri,
    String jwkSetUri,
    String requiredScope,
    @DurationUnit(ChronoUnit.SECONDS) Duration clockSkew,
    Exchange exchange,
    AdminApi adminApi,
    Changes changes,
    Limits limits,
    List<String> allowedOrigins,
    List<String> allowedHosts,
    LegacyClients legacyClients) {

  static final String PREFIX = "fluxgate.studio.mcp.";
  static final String WELL_KNOWN_PATH = "/.well-known/oauth-protected-resource";
  static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);
  static final Duration MAX_CACHE = Duration.ofMinutes(5);
  static final Duration MAX_TIME_LIMIT = Duration.ofSeconds(60);

  /** An ordinary tool call has up to about 500 bytes. A smaller limit was probably meant in KB. */
  static final int MIN_REQUEST_BYTES = 1024;

  private static final Pattern SCOPE_TOKEN = Pattern.compile("[\\x21\\x23-\\x5B\\x5D-\\x7E]+");
  private static final Pattern HOST_ENTRY = Pattern.compile("[A-Za-z0-9.\\-\\[\\]:]+");

  public StudioMcpProperties {
    URI publicUri = Checks.httpUrl("public-url", "STUDIO_MCP_PUBLIC_URL", publicUrl, false);
    publicUrl = publicUrl.trim();
    if (Checks.blank(resourceMetadataUrl)) {
      resourceMetadataUrl = deriveResourceMetadataUrl(publicUri);
    } else {
      Checks.httpUrl(
          "resource-metadata-url", "STUDIO_MCP_RESOURCE_METADATA_URL", resourceMetadataUrl, false);
      resourceMetadataUrl = resourceMetadataUrl.trim();
    }
    Checks.httpUrl("issuer-uri", "KEYCLOAK_ISSUER_URI", issuerUri, false);
    issuerUri = issuerUri.trim();
    Checks.httpUrl("jwk-set-uri", "KEYCLOAK_JWK_SET_URI", jwkSetUri, true);
    jwkSetUri = jwkSetUri.trim();
    requiredScope =
        Checks.text("required-scope", "STUDIO_MCP_REQUIRED_SCOPE", requiredScope).trim();
    if (!SCOPE_TOKEN.matcher(requiredScope).matches()) {
      throw Checks.invalid(
          "required-scope", "STUDIO_MCP_REQUIRED_SCOPE", "must be one OAuth scope name");
    }
    Checks.present("clock-skew", "STUDIO_MCP_CLOCK_SKEW", clockSkew);
    if (clockSkew.isNegative() || clockSkew.compareTo(MAX_CLOCK_SKEW) > 0) {
      throw Checks.invalid(
          "clock-skew", "STUDIO_MCP_CLOCK_SKEW", "must be between 0 seconds and 5 minutes");
    }
    Checks.present("exchange.client-secret", "STUDIO_MCP_CLIENT_SECRET", exchange);
    Checks.httpUrl(
        "exchange.token-endpoint", "STUDIO_MCP_TOKEN_ENDPOINT", exchange.tokenEndpoint(), true);
    Checks.present("admin-api.base-url", "STUDIO_ADMIN_API_URL", adminApi);
    Checks.present("changes.console-url", "STUDIO_CONSOLE_URL", changes);
    Checks.present("limits.calls-per-minute", "STUDIO_MCP_CALLS_PER_MINUTE", limits);
    Checks.present("legacy-clients.enabled", "STUDIO_MCP_LEGACY_CLIENTS", legacyClients);
    allowedOrigins = Checks.list("allowed-origins", "STUDIO_MCP_ALLOWED_ORIGINS", allowedOrigins);
    for (String origin : allowedOrigins) {
      if (!exactOrigin(origin)) {
        throw Checks.invalid(
            "allowed-origins",
            "STUDIO_MCP_ALLOWED_ORIGINS",
            "must list origins the way a browser sends them, such as https://studio.example.com,"
                + " in lower case, without a default port, path or wildcard");
      }
    }
    allowedHosts = Checks.list("allowed-hosts", "STUDIO_MCP_ALLOWED_HOSTS", allowedHosts);
    for (String host : allowedHosts) {
      if (!HOST_ENTRY.matcher(host).matches()) {
        throw Checks.invalid(
            "allowed-hosts",
            "STUDIO_MCP_ALLOWED_HOSTS",
            "must list host names with an optional port such as mcp.example.com:8091");
      }
    }
  }

  /** The origin of the public address followed by the well known path and the endpoint path. */
  static String deriveResourceMetadataUrl(URI publicUri) {
    String path = publicUri.getRawPath() == null ? "" : publicUri.getRawPath();
    if ("/".equals(path)) {
      path = "";
    }
    return publicUri.getScheme() + "://" + publicUri.getRawAuthority() + WELL_KNOWN_PATH + path;
  }

  /** A browser sends scheme and host in lower case, no default port and nothing behind them. */
  private static boolean exactOrigin(String origin) {
    URI uri;
    try {
      uri = new URI(origin);
    } catch (URISyntaxException e) {
      return false;
    }
    boolean secure = "https".equals(uri.getScheme());
    boolean web = secure || "http".equals(uri.getScheme());
    if (!web || uri.getHost() == null || uri.getPort() > 65535) {
      return false;
    }
    int defaultPort = secure ? 443 : 80;
    String port = uri.getPort() < 0 || uri.getPort() == defaultPort ? "" : ":" + uri.getPort();
    return origin.equals(uri.getScheme() + "://" + uri.getHost().toLowerCase(Locale.ROOT) + port);
  }

  /** The token exchange with the authorization server. */
  public record Exchange(
      String tokenEndpoint,
      String clientId,
      String clientSecret,
      String audience,
      List<String> allowedRoles,
      @DurationUnit(ChronoUnit.SECONDS) Duration connectTimeout,
      @DurationUnit(ChronoUnit.SECONDS) Duration readTimeout,
      @DurationUnit(ChronoUnit.SECONDS) Duration cacheMax) {

    public Exchange {
      // Its form is checked outside, after the issuer, because its default is made of the issuer.
      tokenEndpoint =
          Checks.text("exchange.token-endpoint", "STUDIO_MCP_TOKEN_ENDPOINT", tokenEndpoint).trim();
      clientId = Checks.text("exchange.client-id", "STUDIO_MCP_CLIENT_ID", clientId).trim();
      Checks.text("exchange.client-secret", "STUDIO_MCP_CLIENT_SECRET", clientSecret);
      // It is not trimmed like the others, because a blank can belong to a secret.
      if (clientSecret.chars().anyMatch(Character::isISOControl)) {
        throw Checks.invalid(
            "exchange.client-secret",
            "STUDIO_MCP_CLIENT_SECRET",
            "must not hold a line break or another control character");
      }
      audience = Checks.text("exchange.audience", "STUDIO_MCP_UPSTREAM_AUDIENCE", audience).trim();
      allowedRoles =
          Checks.list("exchange.allowed-roles", "STUDIO_MCP_UPSTREAM_ALLOWED_ROLES", allowedRoles);
      if (allowedRoles.isEmpty()) {
        throw Checks.invalid(
            "exchange.allowed-roles",
            "STUDIO_MCP_UPSTREAM_ALLOWED_ROLES",
            "must name at least one realm role");
      }
      Checks.timeLimit(
          "exchange.connect-timeout", "STUDIO_MCP_EXCHANGE_CONNECT_TIMEOUT", connectTimeout);
      Checks.timeLimit("exchange.read-timeout", "STUDIO_MCP_EXCHANGE_READ_TIMEOUT", readTimeout);
      Checks.present("exchange.cache-max", "STUDIO_MCP_TOKEN_CACHE_SECONDS", cacheMax);
      if (cacheMax.isNegative() || cacheMax.compareTo(MAX_CACHE) > 0) {
        throw Checks.invalid(
            "exchange.cache-max",
            "STUDIO_MCP_TOKEN_CACHE_SECONDS",
            "must be between 0 seconds and 5 minutes");
      }
    }

    /** True when the realm role is one of the allowed ones. Upper and lower case do not matter. */
    public boolean allowsRole(String role) {
      if (role == null) {
        return false;
      }
      for (String allowed : allowedRoles) {
        if (allowed.equalsIgnoreCase(role)) {
          return true;
        }
      }
      return false;
    }

    @Override
    public String toString() {
      return "Exchange[tokenEndpoint="
          + tokenEndpoint
          + ", clientId="
          + clientId
          + ", clientSecret=hidden, audience="
          + audience
          + ", allowedRoles="
          + allowedRoles
          + ", connectTimeout="
          + connectTimeout
          + ", readTimeout="
          + readTimeout
          + ", cacheMax="
          + cacheMax
          + "]";
    }
  }

  /** The Admin API that the tools read from. The base address never ends with a slash. */
  public record AdminApi(
      String baseUrl,
      @DurationUnit(ChronoUnit.SECONDS) Duration connectTimeout,
      @DurationUnit(ChronoUnit.SECONDS) Duration timeout,
      int maxResponseBytes) {

    public AdminApi {
      Checks.httpUrl("admin-api.base-url", "STUDIO_ADMIN_API_URL", baseUrl, false);
      baseUrl = baseUrl.trim();
      while (baseUrl.endsWith("/")) {
        baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
      }
      Checks.timeLimit(
          "admin-api.connect-timeout", "STUDIO_MCP_UPSTREAM_CONNECT_TIMEOUT", connectTimeout);
      Checks.timeLimit("admin-api.timeout", "STUDIO_MCP_UPSTREAM_TIMEOUT", timeout);
      Checks.atLeastOne(
          "admin-api.max-response-bytes",
          "STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES",
          maxResponseBytes);
    }
  }

  /**
   * The tools that prepare a change of a rule. They exist only when the address of the console is
   * known, because an administrator reviews and saves the change there. The address ends with the
   * port or the host. The check of token buckets has to match the one of the Admin API.
   */
  public record Changes(String consoleUrl, boolean checkRedisLimits) {

    public Changes {
      if (Checks.blank(consoleUrl)) {
        consoleUrl = "";
      } else {
        URI console =
            Checks.httpUrl("changes.console-url", "STUDIO_CONSOLE_URL", consoleUrl, false);
        String path = console.getRawPath();
        if (path != null && !path.isEmpty() && !path.equals("/")) {
          throw Checks.invalid(
              "changes.console-url",
              "STUDIO_CONSOLE_URL",
              "must be the address of the console without a path, such as"
                  + " https://studio.example.com");
        }
        consoleUrl = console.getScheme() + "://" + console.getRawAuthority();
      }
    }

    /** True when the tools that prepare a change are there. */
    public boolean prepared() {
      return !consoleUrl.isEmpty();
    }
  }

  /** Limits for tool calls, results and request bodies. */
  public record Limits(int callsPerMinute, int maxResultBytes, int maxRequestBytes) {

    public Limits {
      Checks.atLeastOne("limits.calls-per-minute", "STUDIO_MCP_CALLS_PER_MINUTE", callsPerMinute);
      Checks.atLeastOne("limits.max-result-bytes", "STUDIO_MCP_MAX_RESULT_BYTES", maxResultBytes);
      if (maxRequestBytes < MIN_REQUEST_BYTES) {
        throw Checks.invalid(
            "limits.max-request-bytes",
            "STUDIO_MCP_MAX_REQUEST_BYTES",
            "counts bytes and must be " + MIN_REQUEST_BYTES + " or more");
      }
    }
  }

  /** The second server for clients of protocol revisions before the current one. */
  public record LegacyClients(boolean enabled) {}

  /** Small checks that produce the same kind of message for every property. */
  static final class Checks {

    private Checks() {}

    static IllegalArgumentException invalid(String property, String variable, String rule) {
      return new IllegalArgumentException(
          PREFIX + property + " (environment variable " + variable + ") " + rule);
    }

    static boolean blank(String value) {
      return value == null || value.isBlank();
    }

    static void present(String property, String variable, Object value) {
      if (value == null) {
        throw invalid(property, variable, "is required");
      }
    }

    static String text(String property, String variable, String value) {
      if (blank(value)) {
        throw invalid(property, variable, "is required");
      }
      return value;
    }

    /** A request waits as long as such a limit allows, so 8000 meant as milliseconds must fail. */
    static void timeLimit(String property, String variable, Duration value) {
      present(property, variable, value);
      if (value.isZero() || value.isNegative() || value.compareTo(MAX_TIME_LIMIT) > 0) {
        throw invalid(
            property,
            variable,
            "must be longer than zero and at most 60 seconds, a plain number counts as seconds");
      }
    }

    static void atLeastOne(String property, String variable, int value) {
      if (value < 1) {
        throw invalid(property, variable, "must be 1 or more");
      }
    }

    static List<String> list(String property, String variable, List<String> values) {
      List<String> cleaned = new ArrayList<>();
      if (values == null) {
        return List.of();
      }
      for (String value : values) {
        if (blank(value)) {
          throw invalid(property, variable, "must not contain an empty entry");
        }
        cleaned.add(value.trim());
      }
      return List.copyOf(cleaned);
    }

    static URI httpUrl(String property, String variable, String value, boolean queryAllowed) {
      String rule =
          queryAllowed
              ? "must be an absolute http or https URL without fragment, its port 65535 at most"
              : "must be an absolute http or https URL without query or fragment, its port 65535"
                  + " at most";
      URI uri;
      try {
        uri = new URI(text(property, variable, value).trim());
      } catch (URISyntaxException e) {
        throw invalid(property, variable, rule);
      }
      String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
      boolean web = scheme.equals("http") || scheme.equals("https");
      boolean plain = uri.getRawUserInfo() == null && uri.getRawFragment() == null;
      boolean queryFits = queryAllowed || uri.getRawQuery() == null;
      boolean portFits = uri.getPort() <= 65535;
      if (web && uri.getHost() == null && uri.getRawAuthority() != null) {
        throw invalid(
            property,
            variable,
            "must name a host of letters from a to z, digits, dots and hyphens, and a port of"
                + " digits, 65535 at most. An underscore does not work, and a name with other"
                + " letters needs its xn-- form");
      }
      if (!web || uri.getHost() == null || !plain || !queryFits || !portFits) {
        throw invalid(property, variable, rule);
      }
      return uri;
    }
  }
}
