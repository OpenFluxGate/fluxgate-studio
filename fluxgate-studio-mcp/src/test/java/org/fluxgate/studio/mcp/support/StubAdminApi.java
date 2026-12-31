package org.fluxgate.studio.mcp.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.fluxgate.studio.mcp.support.Fixtures.Fixture;
import tools.jackson.databind.json.JsonMapper;

/**
 * A small Admin API for tests. It listens on a free port of the loopback interface and replays
 * captured answers of the real Admin API 0.6.1 by method, path and query. What it answers is
 * scripted per subject, and the subject is read from the bearer token of a request, so tests that
 * use different subjects never disturb each other. It records every request with a fingerprint of
 * the bearer and never keeps the bearer itself.
 */
public final class StubAdminApi implements AutoCloseable {

  /** Status of the answer to a request that no script of the subject covers. */
  public static final int NO_FIXTURE_STATUS = 599;

  /** A text inside scripted faults that must never show up in an answer of the MCP server. */
  public static final String BODY_MARKER = "stub-upstream-body-marker-5381";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final int SLICE_BYTES = 65_536;

  /** What the stub does instead of replaying a fixture. */
  public enum FaultKind {
    STATUS,
    GARBAGE,
    OVERSIZED,
    RESET,
    DELAY,
    SLOW_BODY,
    REDIRECT
  }

  /** A scripted fault. Use the factory methods. */
  public record Fault(
      FaultKind kind, int status, String contentType, String body, Duration delay, int bytes) {

    /** An answer with the given status and body, whatever was asked. */
    public static Fault status(int status, String contentType, String body) {
      return new Fault(FaultKind.STATUS, status, contentType, body, Duration.ZERO, 0);
    }

    /** An answer with the given status and an empty body. */
    public static Fault status(int status) {
      return status(status, null, "");
    }

    /** Status 200 with a body that is not JSON. */
    public static Fault garbage() {
      return new Fault(
          FaultKind.GARBAGE, 200, "application/json", "not json " + BODY_MARKER, Duration.ZERO, 0);
    }

    /** Status 200 with a JSON body of the given size. The length is announced or not. */
    public static Fault oversized(int bytes, boolean announced) {
      return new Fault(
          FaultKind.OVERSIZED, 200, "application/json", announced ? "announced" : "", null, bytes);
    }

    /** The connection is closed without any answer. */
    public static Fault reset() {
      return new Fault(FaultKind.RESET, 0, null, "", Duration.ZERO, 0);
    }

    /** Nothing is sent for the given time, then the scripted fixture is answered. */
    public static Fault delay(Duration delay) {
      return new Fault(FaultKind.DELAY, 0, null, "", delay, 0);
    }

    /** Status and headers are sent at once, the body only after the given time. */
    public static Fault slowBody(Duration delay) {
      return new Fault(FaultKind.SLOW_BODY, 200, "application/json", "{}", delay, 0);
    }

    /** Status 302 to another path of this stub, where a JSON answer waits. */
    public static Fault redirect() {
      return new Fault(FaultKind.REDIRECT, 302, null, "", Duration.ZERO, 0);
    }
  }

  /** One recorded request. Parameters are the decoded query values by name. */
  public record Recorded(
      String subject,
      String method,
      String path,
      String rawQuery,
      Map<String, String> parameters,
      String bearerSha256,
      String accept,
      String contentType,
      String body,
      List<String> headerNames) {}

  /** The script of one subject. */
  public final class Script {

    private final Map<String, Fixture> routes = new ConcurrentHashMap<>();
    private volatile Fault fault;

    /** Replays each fixture for the request it was captured for. */
    public Script serve(String... fixtureNames) {
      for (String name : fixtureNames) {
        Fixture fixture = Fixtures.load(name);
        routes.put(key(fixture.method(), fixture.path(), fixture.query()), fixture);
      }
      return this;
    }

    /** Replays the fixture for another request. The target is a path with an optional query. */
    public Script serveFor(String method, String target, String fixtureName) {
      int mark = target.indexOf('?');
      String path = mark < 0 ? target : target.substring(0, mark);
      String query = mark < 0 ? null : target.substring(mark + 1);
      routes.put(key(method, path, query), Fixtures.load(fixtureName));
      return this;
    }

    /** Replays the fixture for every request with this method and path, whatever the query. */
    public Script serveAnyQuery(String method, String path, String fixtureName) {
      routes.put(method + " " + path + " *", Fixtures.load(fixtureName));
      return this;
    }

    /** Answers one request with a body that no capture holds. The target may have a query. */
    public Script answer(String method, String target, int status, String body) {
      int mark = target.indexOf('?');
      String path = mark < 0 ? target : target.substring(0, mark);
      String query = mark < 0 ? null : target.substring(mark + 1);
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      routes.put(
          key(method, path, query),
          new Fixture(target, method, path, query, status, "application/json", null, bytes));
      return this;
    }

    /** Answers every request of the subject with the fault. Null switches the fault off. */
    public Script fault(Fault value) {
      this.fault = value;
      return this;
    }
  }

  private final HttpServer server;
  private final ExecutorService executor;
  private final String baseUrl;
  private final Map<String, Script> scripts = new ConcurrentHashMap<>();
  private final AtomicInteger unfinishedAnswers = new AtomicInteger();
  private final AtomicLong sentOfLargeAnswers = new AtomicLong();
  private final List<Recorded> requests = Collections.synchronizedList(new ArrayList<>());

  private StubAdminApi() {
    try {
      this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      this.executor = Executors.newCachedThreadPool();
      this.server.setExecutor(executor);
      this.server.createContext("/", this::handle);
      this.server.start();
      this.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    } catch (IOException e) {
      throw new IllegalStateException("The stub Admin API failed to start", e);
    }
  }

  /** Starts a stub on a free port. */
  public static StubAdminApi start() {
    return new StubAdminApi();
  }

  public String baseUrl() {
    return baseUrl;
  }

  /** The script of the subject, made on first use. */
  public Script subject(String subject) {
    return scripts.computeIfAbsent(subject, ignored -> new Script());
  }

  public List<Recorded> requests() {
    synchronized (requests) {
      return List.copyOf(requests);
    }
  }

  public List<Recorded> requestsOf(String subject) {
    return requests().stream().filter(request -> subject.equals(request.subject())).toList();
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try {
      answer(exchange);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (RuntimeException e) {
      respond(exchange, 598, "application/json", "{\"error\":\"stub_failure\"}".getBytes());
    } finally {
      exchange.close();
    }
  }

  private void answer(HttpExchange exchange) throws IOException, InterruptedException {
    String method = exchange.getRequestMethod();
    String path = exchange.getRequestURI().getRawPath();
    String rawQuery = exchange.getRequestURI().getRawQuery();
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    String authorization = exchange.getRequestHeaders().getFirst("Authorization");
    String bearer =
        authorization != null && authorization.startsWith("Bearer ")
            ? authorization.substring("Bearer ".length())
            : null;
    String subject = bearer == null ? null : subjectOf(bearer);
    List<String> headerNames = new ArrayList<>();
    exchange
        .getRequestHeaders()
        .keySet()
        .forEach(name -> headerNames.add(name.toLowerCase(Locale.ROOT)));
    Collections.sort(headerNames);
    requests.add(
        new Recorded(
            subject,
            method,
            path,
            rawQuery,
            parameters(rawQuery),
            bearer == null ? null : StubIssuer.sha256(bearer),
            exchange.getRequestHeaders().getFirst("Accept"),
            exchange.getRequestHeaders().getFirst("Content-Type"),
            body,
            List.copyOf(headerNames)));
    if (path.equals("/redirected")) {
      respond(exchange, 200, "application/json", "{\"redirected\":true}".getBytes());
      return;
    }
    if (subject == null) {
      respond(exchange, 401, null, new byte[0]);
      return;
    }
    Script script = subject(subject);
    Fault fault = script.fault;
    if (fault != null && fault.kind() != FaultKind.DELAY) {
      fail(exchange, fault);
      return;
    }
    if (fault != null) {
      Thread.sleep(fault.delay().toMillis());
    }
    Fixture fixture = script.routes.get(key(method, path, rawQuery));
    if (fixture == null) {
      fixture = script.routes.get(method + " " + path + " *");
    }
    if (fixture == null) {
      respond(
          exchange,
          NO_FIXTURE_STATUS,
          "application/json",
          "{\"error\":\"no fixture is scripted for this request\"}".getBytes());
      return;
    }
    if (fixture.challenge() != null) {
      exchange.getResponseHeaders().add("WWW-Authenticate", fixture.challenge());
    }
    respond(exchange, fixture.status(), fixture.contentType(), fixture.body());
  }

  private void fail(HttpExchange exchange, Fault fault) throws IOException, InterruptedException {
    switch (fault.kind()) {
      case STATUS, GARBAGE ->
          respond(
              exchange,
              fault.status(),
              fault.contentType(),
              fault.body().getBytes(StandardCharsets.UTF_8));
      case OVERSIZED -> {
        byte[] large = ("\"" + "x".repeat(fault.bytes() - 2) + "\"").getBytes();
        exchange.getResponseHeaders().add("Content-Type", fault.contentType());
        exchange.sendResponseHeaders(200, fault.body().isEmpty() ? 0 : large.length);
        unfinishedAnswers.incrementAndGet();
        try (OutputStream out = exchange.getResponseBody()) {
          for (int at = 0; at < large.length; at += SLICE_BYTES) {
            int slice = Math.min(SLICE_BYTES, large.length - at);
            out.write(large, at, slice);
            sentOfLargeAnswers.addAndGet(slice);
          }
        } catch (IOException closedByClient) {
          // The client stops reading as soon as it knows that the body is too large.
        } finally {
          unfinishedAnswers.decrementAndGet();
        }
      }
      case RESET -> {
        // Closing without an answer drops the connection.
      }
      case SLOW_BODY -> {
        exchange.getResponseHeaders().add("Content-Type", fault.contentType());
        exchange.sendResponseHeaders(200, 0);
        OutputStream out = exchange.getResponseBody();
        out.write('{');
        out.flush();
        Thread.sleep(fault.delay().toMillis());
        try {
          out.write('}');
          out.close();
        } catch (IOException closedByClient) {
          // The client gave up, which is what the test wants to see.
        }
      }
      case REDIRECT -> {
        exchange.getResponseHeaders().add("Location", baseUrl + "/redirected");
        respond(exchange, 302, null, new byte[0]);
      }
      default -> throw new IllegalStateException("Unknown fault");
    }
  }

  /** Number of large answers that wait for a client that neither reads nor closes. */
  public int unfinishedAnswers() {
    return unfinishedAnswers.get();
  }

  /** Number of bytes that all large answers together could send so far. */
  public long sentOfLargeAnswers() {
    return sentOfLargeAnswers.get();
  }

  private static void respond(HttpExchange exchange, int status, String contentType, byte[] body)
      throws IOException {
    if (contentType != null) {
      exchange.getResponseHeaders().add("Content-Type", contentType);
    }
    exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    if (body.length > 0) {
      exchange.getResponseBody().write(body);
    }
  }

  // A request and a fixture meet when method, path and the decoded query values are the same.
  private static String key(String method, String path, String rawQuery) {
    return method + " " + path + " " + parameters(rawQuery);
  }

  private static Map<String, String> parameters(String rawQuery) {
    Map<String, String> parameters = new TreeMap<>();
    if (rawQuery == null || rawQuery.isEmpty()) {
      return parameters;
    }
    for (String pair : rawQuery.split("&")) {
      int equals = pair.indexOf('=');
      String name = equals < 0 ? pair : pair.substring(0, equals);
      String value = equals < 0 ? "" : pair.substring(equals + 1);
      parameters.put(
          URLDecoder.decode(name, StandardCharsets.UTF_8),
          URLDecoder.decode(value, StandardCharsets.UTF_8));
    }
    return parameters;
  }

  private static String subjectOf(String bearer) {
    try {
      String[] parts = bearer.split("\\.");
      byte[] claims = Base64.getUrlDecoder().decode(parts[1]);
      return JSON.readTree(claims).path("sub").asString(null);
    } catch (RuntimeException notAToken) {
      return null;
    }
  }
}
