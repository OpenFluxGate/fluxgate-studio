package org.fluxgate.studio.mcp.support;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.json.JsonMapper;

/**
 * A small authorization server for tests. It listens on a free port of the loopback interface, owns
 * RSA keys that are made when it starts, serves its key set, mints access tokens with any claims a
 * test asks for, and has a token exchange endpoint whose behaviour a test scripts per subject. It
 * records every exchange request without keeping a secret in the record.
 */
public final class StubIssuer implements AutoCloseable {

  public static final String CLIENT_ID = "fluxgate-studio-mcp";
  public static final String UPSTREAM_AUDIENCE = "fluxgate-studio-admin-api";
  public static final String EXCHANGE_GRANT = "urn:ietf:params:oauth:grant-type:token-exchange";
  public static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";

  private static final String REALM_PATH = "/realms/fluxgate";
  private static final String CERTS_PATH = REALM_PATH + "/protocol/openid-connect/certs";
  private static final String TOKEN_PATH = REALM_PATH + "/protocol/openid-connect/token";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** What the exchange endpoint does for one subject. */
  public enum Mode {
    /** A token for the subject with the scripted roles, audience and lifetime. */
    TOKEN,
    /** Status 400 with the error pair that Keycloak sends for a subject token it rejects. */
    INVALID_TOKEN,
    INVALID_GRANT,
    /** Status 401 with the error value for a subject token that other servers than Keycloak use. */
    INVALID_TOKEN_VALUE,
    UNAUTHORIZED_CLIENT,
    /** Status 403 with the answer of Keycloak for a client outside the token audience. */
    CLIENT_NOT_IN_AUDIENCE,
    /** Status 400 with invalid request and another description than the rejected token one. */
    OTHER_INVALID_REQUEST,
    SERVER_ERROR,
    /** Status 503, as a proxy answers for an authorization server that restarts. */
    SERVICE_UNAVAILABLE,
    /** Status 408, 425 and 429, as a proxy answers that asks for another try later. */
    REQUEST_TIMEOUT,
    TOO_EARLY,
    TOO_MANY_REQUESTS,
    /** Status 200 with a body that comes one byte at a time and does not end. */
    STALLED_BODY,
    /** The connection is closed without any answer. */
    CONNECTION_RESET,
    /** Status 200 with a body that is not JSON. */
    GARBAGE,
    /** Status 200 with a JSON body that holds no token. */
    NO_TOKEN,
    /** Status 200 with a body that grows by half a megabyte at a time and does not end. */
    ENDLESS_BODY,
    /** Status 200 with a body far beyond what a token answer needs. */
    OVERSIZED,
    /** Status 302 to another address. */
    REDIRECT
  }

  /** The scripted behaviour for one subject. Instances are immutable. */
  public record Script(
      Mode mode,
      Duration delay,
      long lifetimeSeconds,
      List<String> roles,
      List<String> audience,
      String subjectOverride,
      boolean withoutExpiry,
      String key) {

    public static Script user() {
      return new Script(
          Mode.TOKEN,
          Duration.ZERO,
          300,
          List.of("user"),
          List.of(UPSTREAM_AUDIENCE),
          null,
          false,
          "main");
    }

    public static Script of(Mode mode) {
      return user().withMode(mode);
    }

    public Script withMode(Mode value) {
      return new Script(
          value, delay, lifetimeSeconds, roles, audience, subjectOverride, withoutExpiry, key);
    }

    public Script withDelay(Duration value) {
      return new Script(
          mode, value, lifetimeSeconds, roles, audience, subjectOverride, withoutExpiry, key);
    }

    public Script withLifetime(long seconds) {
      return new Script(mode, delay, seconds, roles, audience, subjectOverride, withoutExpiry, key);
    }

    public Script withRoles(String... values) {
      return new Script(
          mode,
          delay,
          lifetimeSeconds,
          values == null ? null : List.of(values),
          audience,
          subjectOverride,
          withoutExpiry,
          key);
    }

    public Script withoutRoles() {
      return new Script(
          mode, delay, lifetimeSeconds, null, audience, subjectOverride, withoutExpiry, key);
    }

    public Script withAudience(String... values) {
      return new Script(
          mode,
          delay,
          lifetimeSeconds,
          roles,
          List.of(values),
          subjectOverride,
          withoutExpiry,
          key);
    }

    public Script withSubject(String value) {
      return new Script(mode, delay, lifetimeSeconds, roles, audience, value, withoutExpiry, key);
    }

    public Script withoutTokenExpiry() {
      return new Script(mode, delay, lifetimeSeconds, roles, audience, subjectOverride, true, key);
    }

    public Script withKey(String value) {
      return new Script(
          mode, delay, lifetimeSeconds, roles, audience, subjectOverride, withoutExpiry, value);
    }
  }

  /** One recorded request to the exchange endpoint. It holds fingerprints, never a token. */
  public record ExchangeRecord(
      String subject,
      String subjectTokenSha256,
      String method,
      String contentType,
      String clientAuthentication,
      Map<String, String> parameters,
      Mode mode,
      String issuedTokenSha256) {}

  /** What a test wants inside a minted token. Every field has a usable default. */
  public static final class TokenSpec {
    private String subject;
    private boolean omitSubject;
    private List<String> audience;
    private boolean omitAudience;
    private String scope = "studio.read";
    private String issuer;
    private long expiresInSeconds = 300;
    private boolean omitExpiry;
    private Long notBeforeInSeconds;
    private String key = "main";
    private String algorithm = "RS256";
    private String type = "JWT";
    private String authorizedParty = "test-client";
    private List<String> realmRoles;
    private final Map<String, Object> extraClaims = new LinkedHashMap<>();

    private TokenSpec(String subject) {
      this.subject = subject;
    }

    public TokenSpec subject(String value) {
      this.subject = value;
      return this;
    }

    public TokenSpec withoutSubject() {
      this.omitSubject = true;
      return this;
    }

    public TokenSpec audience(String... values) {
      this.audience = List.of(values);
      return this;
    }

    public TokenSpec withoutAudience() {
      this.omitAudience = true;
      return this;
    }

    public TokenSpec scope(String value) {
      this.scope = value;
      return this;
    }

    public TokenSpec issuer(String value) {
      this.issuer = value;
      return this;
    }

    public TokenSpec expiresIn(long seconds) {
      this.expiresInSeconds = seconds;
      return this;
    }

    public TokenSpec withoutExpiry() {
      this.omitExpiry = true;
      return this;
    }

    public TokenSpec notBeforeIn(long seconds) {
      this.notBeforeInSeconds = seconds;
      return this;
    }

    /** One of main, rogue for another key with the same key id, or unknown for a key id. */
    public TokenSpec key(String value) {
      this.key = value;
      return this;
    }

    /** RS256, another RSA algorithm, HS256 for a key confusion attempt, or none for unsigned. */
    public TokenSpec algorithm(String value) {
      this.algorithm = value;
      return this;
    }

    /** The type header. Null leaves the header out. */
    public TokenSpec type(String value) {
      this.type = value;
      return this;
    }

    public TokenSpec authorizedParty(String value) {
      this.authorizedParty = value;
      return this;
    }

    public TokenSpec realmRoles(String... values) {
      this.realmRoles = List.of(values);
      return this;
    }

    public TokenSpec claim(String name, Object value) {
      this.extraClaims.put(name, value);
      return this;
    }
  }

  private final HttpServer server;
  private final ExecutorService executor;
  private final String issuer;
  private final String clientSecret;
  private final List<String> defaultAudience;
  private final RSAKey mainKey;
  private final RSAKey rogueKeySameKid;
  private final RSAKey unknownKey;
  private final Map<String, Script> scripts = new ConcurrentHashMap<>();
  private final List<ExchangeRecord> exchanges = Collections.synchronizedList(new ArrayList<>());
  private final Set<String> issuedTokens = ConcurrentHashMap.newKeySet();
  private final Set<String> mintedTokens = ConcurrentHashMap.newKeySet();
  private final Set<String> requestedPaths = ConcurrentHashMap.newKeySet();
  private final AtomicInteger keySetRequests = new AtomicInteger();
  private final AtomicInteger abandonedAnswers = new AtomicInteger();
  private volatile boolean keySetFailing;
  private volatile boolean keySetStalling;
  private volatile Duration keySetDelay = Duration.ZERO;
  private volatile String keySetBody;

  private StubIssuer(List<String> defaultAudience) {
    try {
      this.defaultAudience = List.copyOf(defaultAudience);
      this.clientSecret = randomSecret();
      this.mainKey = new RSAKeyGenerator(2048).keyID("stub-key-1").generate();
      this.rogueKeySameKid = new RSAKeyGenerator(2048).keyID("stub-key-1").generate();
      this.unknownKey = new RSAKeyGenerator(2048).keyID("unknown-key").generate();
      this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      this.executor = Executors.newCachedThreadPool();
      this.server.setExecutor(executor);
      this.server.createContext(CERTS_PATH, exchange -> guarded(exchange, this::keySet));
      this.server.createContext(TOKEN_PATH, exchange -> guarded(exchange, this::tokenEndpoint));
      this.server.start();
      this.issuer = "http://127.0.0.1:" + server.getAddress().getPort() + REALM_PATH;
    } catch (Exception e) {
      throw new IllegalStateException("The stub issuer failed to start", e);
    }
  }

  /** Starts a stub on a free port. Minted tokens carry the given audience unless a test says so. */
  public static StubIssuer start(List<String> defaultAudience) {
    return new StubIssuer(defaultAudience);
  }

  // The secret holds characters that need encoding, which proves that the client encodes them.
  private static String randomSecret() {
    byte[] bytes = new byte[24];
    new SecureRandom().nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) + "+/%: &=";
  }

  public String issuer() {
    return issuer;
  }

  public String jwkSetUri() {
    return issuer + "/protocol/openid-connect/certs";
  }

  public String tokenEndpoint() {
    return issuer + "/protocol/openid-connect/token";
  }

  /** Only for wiring the application under test and for searching captured output. */
  public String clientSecret() {
    return clientSecret;
  }

  /** Scripts the exchange endpoint for one subject. Other subjects keep their behaviour. */
  public void script(String subject, Script script) {
    scripts.put(subject, script);
  }

  /** When true the key set endpoint answers with status 500. */
  public void keySetFailing(boolean failing) {
    this.keySetFailing = failing;
  }

  /** When true the key set endpoint sends the first bytes of its answer and then nothing more. */
  public void keySetStalling(boolean stalling) {
    this.keySetStalling = stalling;
  }

  /** How long the key set endpoint waits before it answers. */
  public void keySetDelay(Duration delay) {
    this.keySetDelay = delay;
  }

  /** What the key set endpoint sends in place of its own key set. Null stands for its own. */
  public void keySetBody(String body) {
    this.keySetBody = body;
  }

  public int keySetRequests() {
    return keySetRequests.get();
  }

  /** Every path that was asked for. Sub paths of the two addresses are served like them. */
  public Set<String> requestedPaths() {
    return Set.copyOf(requestedPaths);
  }

  public List<ExchangeRecord> exchanges() {
    synchronized (exchanges) {
      return new ArrayList<>(exchanges);
    }
  }

  public List<ExchangeRecord> exchangesOf(String subject) {
    return exchanges().stream().filter(record -> subject.equals(record.subject())).toList();
  }

  /** Every token the exchange endpoint handed out. Only for searching captured output. */
  public Set<String> issuedTokens() {
    return Set.copyOf(issuedTokens);
  }

  /** Every token a test minted through this stub. Only for searching captured output. */
  public Set<String> mintedTokens() {
    return Set.copyOf(mintedTokens);
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  /** A token specification for the subject with the defaults of a valid inbound token. */
  public TokenSpec token(String subject) {
    return new TokenSpec(subject);
  }

  /** A valid inbound token for the subject. */
  public String mint(String subject) {
    return mint(token(subject));
  }

  public String mint(TokenSpec spec) {
    try {
      Instant now = Instant.now();
      Instant expiry = now.plusSeconds(spec.expiresInSeconds);
      Instant issued = spec.expiresInSeconds > 1 ? now.minusSeconds(1) : expiry.minusSeconds(300);
      JWTClaimsSet.Builder claims =
          new JWTClaimsSet.Builder()
              .issuer(spec.issuer != null ? spec.issuer : issuer)
              .issueTime(Date.from(issued))
              .jwtID(UUID.randomUUID().toString());
      if (!spec.omitSubject) {
        claims.subject(spec.subject);
      }
      if (!spec.omitExpiry) {
        claims.expirationTime(Date.from(expiry));
      }
      if (!spec.omitAudience) {
        claims.audience(spec.audience != null ? spec.audience : defaultAudience);
      }
      if (spec.notBeforeInSeconds != null) {
        claims.notBeforeTime(Date.from(now.plusSeconds(spec.notBeforeInSeconds)));
      }
      if (spec.scope != null) {
        claims.claim("scope", spec.scope);
      }
      if (spec.authorizedParty != null) {
        claims.claim("azp", spec.authorizedParty);
      }
      if (spec.realmRoles != null) {
        claims.claim("realm_access", Map.of("roles", spec.realmRoles));
      }
      spec.extraClaims.forEach(claims::claim);
      String token = sign(spec, claims.build());
      mintedTokens.add(token);
      return token;
    } catch (Exception e) {
      throw new IllegalStateException("Minting a token failed", e);
    }
  }

  private String sign(TokenSpec spec, JWTClaimsSet claims) throws Exception {
    if ("none".equals(spec.algorithm)) {
      String header = "{\"alg\":\"none\",\"typ\":\"JWT\"}";
      return base64Url(header.getBytes(StandardCharsets.UTF_8))
          + "."
          + base64Url(claims.toString().getBytes(StandardCharsets.UTF_8))
          + ".";
    }
    RSAKey key =
        switch (spec.key) {
          case "rogue" -> rogueKeySameKid;
          case "unknown" -> unknownKey;
          default -> mainKey;
        };
    if ("HS256".equals(spec.algorithm)) {
      JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.HS256).keyID(key.getKeyID()).build();
      SignedJWT jwt = new SignedJWT(header, claims);
      jwt.sign(new MACSigner(mainKey.toRSAPublicKey().getEncoded()));
      return jwt.serialize();
    }
    JWSHeader.Builder header =
        new JWSHeader.Builder(JWSAlgorithm.parse(spec.algorithm)).keyID(key.getKeyID());
    if (spec.type != null) {
      header.type(new JOSEObjectType(spec.type));
    }
    SignedJWT jwt = new SignedJWT(header.build(), claims);
    jwt.sign(new RSASSASigner(key));
    return jwt.serialize();
  }

  private static String base64Url(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private interface Handler {
    void handle(HttpExchange exchange) throws Exception;
  }

  private void guarded(HttpExchange exchange, Handler handler) throws IOException {
    requestedPaths.add(exchange.getRequestURI().getPath());
    try {
      handler.handle(exchange);
    } catch (Exception e) {
      respond(exchange, 500, "application/json", "{\"error\":\"stub_failure\"}");
    } finally {
      exchange.close();
    }
  }

  private void keySet(HttpExchange exchange) throws Exception {
    keySetRequests.incrementAndGet();
    Thread.sleep(keySetDelay.toMillis());
    if (keySetFailing) {
      respond(exchange, 500, "application/json", "{\"error\":\"server_error\"}");
      return;
    }
    if (keySetStalling) {
      goOn(exchange, 1);
      return;
    }
    String body = keySetBody != null ? keySetBody : new JWKSet(mainKey.toPublicJWK()).toString();
    respond(exchange, 200, "application/json", body);
  }

  /** How long a stalled answer keeps its connection open. Far longer than any limit under test. */
  public static final Duration STALL = Duration.ofSeconds(20);

  // The head and a few bytes are sent at once, so the timeout for the head never fires.
  private void goOn(HttpExchange exchange, int bytes) throws IOException {
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, 0);
    OutputStream body = exchange.getResponseBody();
    byte[] step = " ".repeat(bytes).getBytes(StandardCharsets.UTF_8);
    long end = System.nanoTime() + STALL.toNanos();
    try {
      while (System.nanoTime() < end) {
        try {
          body.write(step);
          body.flush();
        } catch (IOException closedByTheClient) {
          abandonedAnswers.incrementAndGet();
          return;
        }
        Thread.sleep(50);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** Number of slow answers whose connection the client closed before their end. */
  public int abandonedAnswers() {
    return abandonedAnswers.get();
  }

  private void tokenEndpoint(HttpExchange exchange) throws Exception {
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    Map<String, String> form = parseForm(body);
    String subjectToken = form.get("subject_token");
    String clientAuthentication = authenticateClient(exchange, form);

    String subject = null;
    JWTClaimsSet subjectClaims = null;
    boolean subjectTokenValid = false;
    try {
      SignedJWT parsed = SignedJWT.parse(subjectToken);
      subjectClaims = parsed.getJWTClaimsSet();
      subject = subjectClaims.getSubject();
      Date expiry = subjectClaims.getExpirationTime();
      subjectTokenValid =
          parsed.verify(new RSASSAVerifier(mainKey.toRSAPublicKey()))
              && expiry != null
              && expiry.toInstant().isAfter(Instant.now());
    } catch (Exception e) {
      subjectTokenValid = false;
    }
    Script script = subject == null ? Script.user() : scripts.getOrDefault(subject, Script.user());

    Map<String, String> recorded = new TreeMap<>(form);
    recorded.replaceAll((name, value) -> secretParameter(name) ? "present" : value);
    boolean authenticated = clientAuthentication.equals("basic");
    boolean grantFits = EXCHANGE_GRANT.equals(form.get("grant_type"));
    boolean audienceFits = subjectClaims != null && subjectClaims.getAudience().contains(CLIENT_ID);
    String issued = null;
    if (authenticated
        && grantFits
        && script.mode() == Mode.TOKEN
        && subjectTokenValid
        && audienceFits) {
      issued = issue(script, subjectClaims);
      issuedTokens.add(issued);
    }
    exchanges.add(
        new ExchangeRecord(
            subject,
            subjectToken == null ? null : sha256(subjectToken),
            exchange.getRequestMethod(),
            exchange.getRequestHeaders().getFirst("Content-Type"),
            clientAuthentication,
            Collections.unmodifiableMap(recorded),
            script.mode(),
            issued == null ? null : sha256(issued)));

    if (!script.delay().isZero()) {
      Thread.sleep(script.delay().toMillis());
    }
    if (!authenticated) {
      oauthError(exchange, 401, "invalid_client", "Invalid client or Invalid client credentials");
      return;
    }
    if (!grantFits) {
      oauthError(exchange, 400, "unsupported_grant_type", "Unsupported grant_type");
      return;
    }
    switch (script.mode()) {
      case INVALID_TOKEN -> oauthError(exchange, 400, "invalid_request", "Invalid token");
      case INVALID_GRANT -> oauthError(exchange, 400, "invalid_grant", "Token is not active");
      case INVALID_TOKEN_VALUE -> oauthError(exchange, 401, "invalid_token", "Token expired");
      case UNAUTHORIZED_CLIENT ->
          oauthError(exchange, 400, "unauthorized_client", "Client not allowed to exchange");
      case CLIENT_NOT_IN_AUDIENCE ->
          oauthError(exchange, 403, "access_denied", "Client is not within the token audience");
      case OTHER_INVALID_REQUEST ->
          oauthError(exchange, 400, "invalid_request", "Requested audience not available");
      case SERVER_ERROR -> respond(exchange, 500, "text/html", "<html>internal error</html>");
      case SERVICE_UNAVAILABLE -> respond(exchange, 503, "text/html", "<html>restarting</html>");
      case REQUEST_TIMEOUT -> respond(exchange, 408, "text/html", "<html>timeout</html>");
      case TOO_EARLY -> respond(exchange, 425, "text/html", "<html>too early</html>");
      case TOO_MANY_REQUESTS -> oauthError(exchange, 429, "slow_down", "Too many requests");
      case STALLED_BODY -> goOn(exchange, 1);
      case ENDLESS_BODY -> goOn(exchange, 512 * 1024);
      case CONNECTION_RESET -> {
        // Closing without an answer drops the connection.
      }
      case GARBAGE -> respond(exchange, 200, "application/json", "this is not json");
      case NO_TOKEN -> respond(exchange, 200, "application/json", "{\"token_type\":\"Bearer\"}");
      case OVERSIZED -> respond(exchange, 200, "application/json", "x".repeat(3 * 1024 * 1024));
      case REDIRECT -> {
        exchange.getResponseHeaders().add("Location", issuer + "/elsewhere");
        respond(exchange, 302, "text/plain", "");
      }
      case TOKEN -> {
        if (!subjectTokenValid) {
          oauthError(exchange, 400, "invalid_request", "Invalid token");
          return;
        }
        if (!audienceFits) {
          oauthError(exchange, 403, "access_denied", "Client is not within the token audience");
          return;
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("access_token", issued);
        answer.put("issued_token_type", ACCESS_TOKEN_TYPE);
        answer.put("token_type", "Bearer");
        answer.put("expires_in", script.lifetimeSeconds());
        exchange.getResponseHeaders().add("Cache-Control", "no-store");
        respond(exchange, 200, "application/json", JSON.writeValueAsString(answer));
      }
    }
  }

  private String issue(Script script, JWTClaimsSet subjectClaims) {
    TokenSpec spec =
        new TokenSpec(
            script.subjectOverride() != null
                ? script.subjectOverride()
                : subjectClaims.getSubject());
    spec.audience = script.audience();
    spec.scope = "";
    spec.authorizedParty = CLIENT_ID;
    spec.expiresInSeconds = script.lifetimeSeconds();
    spec.omitExpiry = script.withoutExpiry();
    spec.realmRoles = script.roles();
    spec.key = script.key();
    String token = mint(spec);
    mintedTokens.remove(token);
    return token;
  }

  private static boolean secretParameter(String name) {
    return name.equals("subject_token") || name.equals("client_secret");
  }

  private String authenticateClient(HttpExchange exchange, Map<String, String> form) {
    String header = exchange.getRequestHeaders().getFirst("Authorization");
    if (header == null || !header.startsWith("Basic ")) {
      return form.containsKey("client_id") ? "post" : "none";
    }
    try {
      String decoded =
          new String(
              Base64.getDecoder().decode(header.substring(6).trim()), StandardCharsets.UTF_8);
      int colon = decoded.indexOf(':');
      String id = URLDecoder.decode(decoded.substring(0, colon), StandardCharsets.UTF_8);
      String secret = URLDecoder.decode(decoded.substring(colon + 1), StandardCharsets.UTF_8);
      boolean secretFits =
          MessageDigest.isEqual(
              clientSecret.getBytes(StandardCharsets.UTF_8),
              secret.getBytes(StandardCharsets.UTF_8));
      if (secretFits && "another client:with + and %".equals(id)) {
        return "basic with another client and the right secret";
      }
      return CLIENT_ID.equals(id) && secretFits ? "basic" : "basic with wrong credentials";
    } catch (RuntimeException e) {
      return "basic that cannot be read";
    }
  }

  /** The SHA 256 of a text as lower case hex, the fingerprint used in records and probes. */
  public static String sha256(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static Map<String, String> parseForm(String body) {
    Map<String, String> form = new LinkedHashMap<>();
    if (body == null || body.isBlank()) {
      return form;
    }
    for (String pair : body.split("&")) {
      int equals = pair.indexOf('=');
      String name =
          URLDecoder.decode(equals < 0 ? pair : pair.substring(0, equals), StandardCharsets.UTF_8);
      String value =
          equals < 0 ? "" : URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8);
      form.put(name, value);
    }
    return form;
  }

  private void oauthError(HttpExchange exchange, int status, String error, String description)
      throws IOException {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("error", error);
    body.put("error_description", description);
    respond(exchange, status, "application/json", JSON.writeValueAsString(body));
  }

  private static void respond(HttpExchange exchange, int status, String contentType, String body)
      throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", contentType);
    exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
    if (bytes.length > 0) {
      exchange.getResponseBody().write(bytes);
    }
  }
}
