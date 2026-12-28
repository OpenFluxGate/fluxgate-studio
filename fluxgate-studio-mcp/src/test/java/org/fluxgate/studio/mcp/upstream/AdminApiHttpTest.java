package org.fluxgate.studio.mcp.upstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubAdminApi.Fault;
import org.fluxgate.studio.mcp.support.StubAdminApi.Recorded;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.UpstreamOutcomeChecks;
import org.fluxgate.studio.mcp.tool.ToolErrorCode;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.client.MockClientHttpRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The base client against the stub Admin API, without the application around it. It shows what goes
 * on the wire and how every way an answer can fail leaves the client as a tool failure.
 */
@ExtendWith(OutputCaptureExtension.class)
class AdminApiHttpTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant NOW = Instant.parse("2026-12-25T07:20:47.629Z");
  private static final int MAX_BYTES = 4096;
  private static final long SHORT_MILLIS = 700;
  private static final long USUAL_MILLIS = 20_000;
  private static final StubAdminApi STUB = StubAdminApi.start();
  private static final AdminApiHttp HTTP = client(STUB.baseUrl(), USUAL_MILLIS);

  @AfterAll
  static void stop() {
    HTTP.close();
    STUB.close();
  }

  private static AdminApiHttp client(String baseUrl, long totalMillis) {
    return new AdminApiHttp(
        new StudioMcpProperties.AdminApi(
            baseUrl, Duration.ofSeconds(2), Duration.ofMillis(totalMillis), MAX_BYTES),
        JSON,
        Clock.fixed(NOW, ZoneOffset.UTC),
        LargeAnswerPlaces.forHeap(Runtime.getRuntime().maxMemory(), MAX_BYTES));
  }

  // A text in the shape of a token that names the subject, which is all the stub reads.
  private static String token(String subject) {
    String claims = "{\"sub\":\"" + subject + "\"}";
    return "e30."
        + Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(claims.getBytes(StandardCharsets.UTF_8))
        + ".c2lnbmF0dXJl";
  }

  private static ToolFailure failure(AdminApiHttp.Call call, String subject) {
    return failure(HTTP, call, subject);
  }

  private static ToolFailure failure(AdminApiHttp http, AdminApiHttp.Call call, String subject) {
    ToolFailure failure =
        catchThrowableOfType(ToolFailure.class, () -> http.send(call, token(subject)));
    assertThat(failure).as("a tool failure for %s", subject).isNotNull();
    assertThat(failure.getMessage()).doesNotContain(StubAdminApi.BODY_MARKER);
    return failure;
  }

  // The failure of a call whose answer is exactly this text. The connection is closed after it.
  private static ToolFailure failureOfRawAnswer(String answer) throws IOException {
    RawAdminApi.Script script =
        (number, out) -> {
          RawAdminApi.write(out, answer);
          return false;
        };
    try (RawAdminApi raw = new RawAdminApi(script);
        AdminApiHttp http = client(raw.baseUrl(), USUAL_MILLIS)) {
      return failure(http, AdminApiHttp.call(AdminEndpoint.ME), "http-raw");
    }
  }

  // The only call of this server that is a POST.
  private static AdminApiHttp.Call simulate() {
    return AdminApiHttp.call(AdminEndpoint.SIMULATE).id("r-1").body(JSON.createObjectNode());
  }

  // Sends one POST that fails and tells how many requests arrived for it.
  private static int requestsOfAFailedPost(long totalMillis, RawAdminApi.Script script)
      throws IOException {
    try (RawAdminApi raw = new RawAdminApi(script);
        AdminApiHttp http = client(raw.baseUrl(), totalMillis)) {
      failure(http, simulate(), "http-raw");
      return raw.requests();
    }
  }

  // Lets every try of a request end with this failure and tells how many tries there were.
  private static int tries(HttpMethod method, IOException failure) {
    AtomicInteger tries = new AtomicInteger();
    assertThatThrownBy(
            () ->
                AdminApiHttp.repeatLostPost(
                    new MockClientHttpRequest(method, "http://studio/api"),
                    new byte[0],
                    (request, body) -> {
                      tries.incrementAndGet();
                      throw failure;
                    }))
        .isSameAs(failure);
    return tries.get();
  }

  @Test
  void aCallSendsTheTokenAsBearerAndAsksForJson() {
    String subject = "http-plain";
    STUB.subject(subject).serve("me.user");

    Fetched<JsonNode> fetched = HTTP.send(AdminApiHttp.call(AdminEndpoint.ME), token(subject));

    assertThat(fetched.status()).isEqualTo(200);
    assertThat(fetched.source()).isEqualTo("GET /api/me");
    assertThat(fetched.fetchedAt()).isEqualTo(NOW);
    assertThat(fetched.value().path("roles").toString()).isEqualTo("[\"USER\"]");
    assertThat(fetched.meta().truncated()).isFalse();

    List<Recorded> requests = STUB.requestsOf(subject);
    assertThat(requests).hasSize(1);
    Recorded request = requests.get(0);
    assertThat(request.method()).isEqualTo("GET");
    assertThat(request.path()).isEqualTo("/api/me");
    assertThat(request.rawQuery()).isNull();
    assertThat(request.bearerSha256()).isEqualTo(StubIssuer.sha256(token(subject)));
    assertThat(request.accept()).isEqualTo("application/json");
    assertThat(request.body()).isEmpty();
    assertThat(request.headerNames())
        .contains("authorization", "accept")
        .doesNotContain("cookie", "x-forwarded-for", "forwarded", "origin", "referer");
  }

  @Test
  void aQueryValueArrivesExactlyAsItWasGiven() {
    String subject = "http-query";
    String value = "team a/b;c%d <x>&?#";
    String other = "한글 + = \"quoted\" ~ \ud83d\ude00 \\ %2F ..";
    STUB.subject(subject).serveAnyQuery("GET", "/api/rules", "me.user");

    HTTP.send(
        AdminApiHttp.call(AdminEndpoint.RULES)
            .query("ruleSetId", value)
            .query("other", other)
            .query("page", 0)
            .query("size", 25)
            .query("absent", null),
        token(subject));

    Recorded request = STUB.requestsOf(subject).get(0);
    assertThat(request.parameters())
        .containsOnlyKeys("ruleSetId", "other", "page", "size")
        .containsEntry("ruleSetId", value)
        .containsEntry("other", other)
        .containsEntry("page", "0")
        .containsEntry("size", "25");
    assertThat(request.rawQuery())
        .startsWith("ruleSetId=team%20a%2Fb%3Bc%25d%20%3Cx%3E%26%3F%23&other=")
        .matches("[A-Za-z0-9._~%=&-]+");
  }

  @Test
  void everyByteOutsideTheUnreservedSetIsEncoded() {
    assertThat(AdminApiHttp.encode("AZaz09-._~")).isEqualTo("AZaz09-._~");
    assertThat(AdminApiHttp.encode(" +/?#&=%;:@!$'()*,"))
        .isEqualTo("%20%2B%2F%3F%23%26%3D%25%3B%3A%40%21%24%27%28%29%2A%2C");
    assertThat(AdminApiHttp.encode("한")).isEqualTo("%ED%95%9C");
    assertThat(AdminApiHttp.encode("\r\n\u0000")).isEqualTo("%0D%0A%00");
    assertThat(AdminApiHttp.encode("")).isEmpty();
    for (char current = 0; current < 128; current++) {
      boolean unreserved = String.valueOf(current).matches("[A-Za-z0-9._~-]");
      assertThat(AdminApiHttp.encode(String.valueOf(current)))
          .as("character %d", (int) current)
          .isEqualTo(unreserved ? String.valueOf(current) : String.format("%%%02X", (int) current));
    }
  }

  @Test
  void anIdentifierGoesIntoThePathOnlyWhenItFitsTheStrictPattern() {
    String subject = "http-path";
    STUB.subject(subject).serve("rule.found.user");

    Fetched<JsonNode> fetched =
        HTTP.send(
            AdminApiHttp.call(AdminEndpoint.RULE).id("checkout-api-per-user"), token(subject));
    assertThat(fetched.source()).isEqualTo("GET /api/rules/{id}");
    assertThat(STUB.requestsOf(subject).get(0).path())
        .isEqualTo("/api/rules/checkout-api-per-user");

    for (String id :
        new String[] {
          "a/b", "..", ".", "a b", "a%2Fb", "", "a;b", "a\\b", "a\nb", "x".repeat(129)
        }) {
      assertThatThrownBy(() -> AdminApiHttp.call(AdminEndpoint.RULE).id(id))
          .as("identifier %s", id)
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(() -> AdminApiHttp.call(AdminEndpoint.RULE).id(null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> HTTP.send(AdminApiHttp.call(AdminEndpoint.RULE), token(subject)))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> HTTP.send(AdminApiHttp.call(AdminEndpoint.ME).id("x"), token(subject)))
        .isInstanceOf(IllegalStateException.class);
    assertThat(STUB.requestsOf(subject)).hasSize(1);
  }

  @Test
  void theCallForOneRuleRefusesTheOneWordThatAsksForEveryRule() {
    for (AdminEndpoint endpoint : AdminEndpoint.values()) {
      if (endpoint == AdminEndpoint.RULE) {
        assertThatThrownBy(() -> AdminApiHttp.call(endpoint).id("export"))
            .isInstanceOf(IllegalArgumentException.class);
      } else if (endpoint.hasId()) {
        assertThat(AdminApiHttp.call(endpoint).id("export").uri("http://studio"))
            .hasToString("http://studio" + endpoint.pathTemplate().replace("{id}", "export"));
      }
    }
    for (String id : new String[] {"Export", "EXPORT", "exports", "import"}) {
      assertThat(AdminApiHttp.call(AdminEndpoint.RULE).id(id).uri("http://studio"))
          .hasToString("http://studio/api/rules/" + id);
    }
  }

  @Test
  void aPostCallSendsItsJsonBody() {
    String subject = "http-post";
    STUB.subject(subject).serveFor("POST", "/api/rules/r-1/simulate?ruleSetId=set-1", "me.user");

    Fetched<JsonNode> fetched =
        HTTP.send(
            AdminApiHttp.call(AdminEndpoint.SIMULATE)
                .id("r-1")
                .query("ruleSetId", "set-1")
                .body(JSON.createObjectNode().put("requests", 100).put("seconds", 60)),
            token(subject));

    assertThat(fetched.source()).isEqualTo("POST /api/rules/{id}/simulate");
    Recorded request = STUB.requestsOf(subject).get(0);
    assertThat(request.method()).isEqualTo("POST");
    assertThat(request.contentType()).isEqualTo("application/json");
    assertThat(request.body()).isEqualTo("{\"requests\":100,\"seconds\":60}");
  }

  @Test
  void anAnswerWithAnErrorStatusBecomesTheToolErrorOfTheMapping(CapturedOutput output) {
    String subject = "http-status";
    AdminApiHttp.Call me = AdminApiHttp.call(AdminEndpoint.ME);

    STUB.subject(subject).serveFor("GET", "/api/me", "overview.window-invalid.user");
    ToolFailure rejected = failure(me, subject);
    assertThat(rejected.code()).isEqualTo(ToolErrorCode.INVALID_ARGUMENT);
    assertThat(rejected.getMessage())
        .isEqualTo(
            "The Studio Admin API rejected the request: Invalid field 'window': must be one of: 5m,"
                + " 15m, 1h, 6h, 24h");
    assertThat(rejected.argument()).isNull();
    assertThat(rejected.upstreamStatus()).isEqualTo(400);

    STUB.subject(subject).serveFor("GET", "/api/me", "auth.garbage-token.me");
    ToolFailure refused = failure(me, subject);
    assertThat(refused.code()).isEqualTo(ToolErrorCode.BACKEND_ERROR);
    assertThat(refused.getMessage())
        .isEqualTo("The server is not set up correctly. An operator has to check its log.");
    assertThat(refused.upstreamStatus()).isEqualTo(401);
    assertThat(output.getAll())
        .contains("The Admin API refused the exchanged token for GET /api/me");

    STUB.subject(subject).serveFor("GET", "/api/me", "menu-gate.2-rules-off.rules.user");
    assertThat(failure(me, subject).getMessage()).isEqualTo(UpstreamOutcomeChecks.MENU_OFF);
    STUB.subject(subject).serveFor("GET", "/api/me", "denied.audit-list.user");
    assertThat(failure(me, subject).getMessage()).isEqualTo(UpstreamOutcomeChecks.ROLE_NOT_ALLOWED);

    STUB.subject(subject).serveFor("GET", "/api/me", "outage.mongo-stopped.me.user");
    ToolFailure storage = failure(me, subject);
    assertThat(storage.code()).isEqualTo(ToolErrorCode.BACKEND_UNAVAILABLE);
    assertThat(storage.upstreamStatus()).isEqualTo(503);

    STUB.subject(subject).serveFor("GET", "/api/me", "misc.unknown-path.user");
    ToolFailure broken = failure(me, subject);
    assertThat(broken.code()).isEqualTo(ToolErrorCode.BACKEND_ERROR);
    assertThat(broken.getMessage()).isEqualTo("The Studio Admin API failed to answer the request.");
    assertThat(broken.upstreamStatus()).isEqualTo(500);

    STUB.subject(subject).serveFor("GET", "/api/me", "rule.id-encoded-slash.user");
    ToolFailure page = failure(me, subject);
    assertThat(page.code())
        .as("an HTML page of the servlet container with status 400")
        .isEqualTo(ToolErrorCode.BACKEND_ERROR);
    assertThat(page.upstreamStatus()).isEqualTo(400);
  }

  @Test
  void aRedirectIsNotFollowed() {
    String subject = "http-redirect";
    STUB.subject(subject).fault(Fault.redirect());

    ToolFailure failure = failure(AdminApiHttp.call(AdminEndpoint.ME), subject);

    assertThat(failure.code()).isEqualTo(ToolErrorCode.BACKEND_ERROR);
    assertThat(failure.upstreamStatus()).isEqualTo(302);
    assertThat(STUB.requests().stream().filter(r -> r.path().equals("/redirected")).count())
        .isZero();
  }

  @Test
  void aBodyThatIsNotJsonOrIsEmptyIsAFailureOfTheAdminApi() {
    String subject = "http-garbage";
    STUB.subject(subject).fault(Fault.garbage());
    ToolFailure garbage = failure(AdminApiHttp.call(AdminEndpoint.ME), subject);
    assertThat(garbage.code()).isEqualTo(ToolErrorCode.BACKEND_ERROR);
    assertThat(garbage.upstreamStatus()).isEqualTo(200);

    STUB.subject(subject).fault(Fault.status(200, "application/json", ""));
    assertThat(failure(AdminApiHttp.call(AdminEndpoint.ME), subject).code())
        .isEqualTo(ToolErrorCode.BACKEND_ERROR);
    STUB.subject(subject).fault(Fault.status(204));
    assertThat(failure(AdminApiHttp.call(AdminEndpoint.ME), subject).code())
        .isEqualTo(ToolErrorCode.BACKEND_ERROR);
  }

  @Test
  void aBodyAboveTheLimitIsRefusedWhetherItsLengthIsAnnouncedOrNot() {
    String subject = "http-oversized";
    for (boolean announced : new boolean[] {true, false}) {
      STUB.subject(subject).fault(Fault.oversized(MAX_BYTES + 1, announced));
      ToolFailure failure = failure(AdminApiHttp.call(AdminEndpoint.ME), subject);
      assertThat(failure.code()).isEqualTo(ToolErrorCode.BACKEND_ERROR);
      assertThat(failure.getMessage())
          .isEqualTo(
              "The answer of the Studio Admin API is larger than this server accepts. An operator"
                  + " has to raise the limit.");
      assertThat(failure.upstreamStatus()).isEqualTo(200);

      STUB.subject(subject).fault(Fault.oversized(MAX_BYTES, announced));
      Fetched<JsonNode> fits = HTTP.send(AdminApiHttp.call(AdminEndpoint.ME), token(subject));
      assertThat(fits.value().asString()).hasSize(MAX_BYTES - 2);
    }
  }

  @Test
  void theStatusDecidesWhenTheBodyOfAFailedAnswerIsAboveTheLimit() throws Exception {
    // Cut at the limit this would still be readable JSON, but such a body is never looked at.
    String body = "{\"message\":\"x\"}" + " ".repeat(MAX_BYTES);
    for (String length : new String[] {"Content-Length: " + body.length(), "Connection: close"}) {
      String answer = "HTTP/1.1 403 Forbidden\r\n" + length + "\r\n\r\n" + body;
      ToolFailure failure = failureOfRawAnswer(answer);
      assertThat(failure.code()).as(length).isEqualTo(ToolErrorCode.BACKEND_ERROR);
      assertThat(failure.getMessage()).isEqualTo(UpstreamOutcomeChecks.FAILED);
      assertThat(failure.upstreamStatus()).isEqualTo(403);
    }
  }

  @Test
  void aBodyFarAboveTheLimitIsNotReadToItsEndAndDoesNotKeepItsConnection() throws Exception {
    String subject = "http-far-above";
    for (boolean announced : new boolean[] {true, false}) {
      long before = STUB.sentOfLargeAnswers();
      STUB.subject(subject).fault(Fault.oversized(30_000_000, announced));
      ToolFailure failure = failure(AdminApiHttp.call(AdminEndpoint.ME), subject);
      assertThat(failure.code()).isEqualTo(ToolErrorCode.BACKEND_ERROR);
      for (int i = 0; i < 100 && STUB.unfinishedAnswers() > 0; i++) {
        Thread.sleep(50);
      }
      assertThat(STUB.unfinishedAnswers()).as("announced %s", announced).isZero();
      assertThat(STUB.sentOfLargeAnswers() - before)
          .as("what the other side could send, buffers of the connection included")
          .isLessThan(10_000_000);
    }
  }

  @Test
  void aHeadThatTheHttpClientCannotReadIsAFailureOfTheAdminApiAndOneLineInTheLog(
      CapturedOutput output) throws Exception {
    ToolFailure failure = failureOfRawAnswer("HTTP/1.1 200 OK\r\nContent-Length: many\r\n\r\n{}");

    assertThat(failure.code()).isEqualTo(ToolErrorCode.BACKEND_ERROR);
    assertThat(failure.getMessage())
        .isEqualTo("The Studio Admin API failed to answer the request.");
    assertThat(output.getAll().lines().filter(line -> line.contains("ERROR")))
        .singleElement()
        .asString()
        .contains("The call GET /api/me to the Admin API failed, cause NumberFormatException");
    assertThat(output.getAll()).as("no stack trace").doesNotContain("\tat ");
  }

  @Test
  void noAnswerInTimeAndABrokenConnectionCountAsUnavailable(CapturedOutput output)
      throws Exception {
    String subject = "http-unreachable";
    STUB.subject(subject).fault(Fault.reset());
    ToolFailure reset = failure(AdminApiHttp.call(AdminEndpoint.ME), subject);
    assertThat(reset.code()).isEqualTo(ToolErrorCode.BACKEND_UNAVAILABLE);
    assertThat(reset.getMessage()).isEqualTo("The Studio Admin API did not answer in time.");
    assertThat(reset.upstreamStatus()).isNull();

    STUB.subject(subject).serve("me.user").fault(Fault.delay(Duration.ofMillis(2_500)));
    AdminApiHttp impatient = client(STUB.baseUrl(), SHORT_MILLIS);
    long started = System.nanoTime();
    ToolFailure slow = failure(impatient, AdminApiHttp.call(AdminEndpoint.ME), subject);
    long slowMillis = (System.nanoTime() - started) / 1_000_000;
    assertThat(slow.code()).isEqualTo(ToolErrorCode.BACKEND_UNAVAILABLE);
    assertThat(slowMillis).isBetween(SHORT_MILLIS - 100, 2_000L);

    STUB.subject(subject).fault(Fault.slowBody(Duration.ofMillis(2_500)));
    started = System.nanoTime();
    ToolFailure slowBody = failure(impatient, AdminApiHttp.call(AdminEndpoint.ME), subject);
    long slowBodyMillis = (System.nanoTime() - started) / 1_000_000;
    impatient.close();
    assertThat(slowBody.code()).isEqualTo(ToolErrorCode.BACKEND_UNAVAILABLE);
    assertThat(slowBodyMillis)
        .as("the time limit covers the body")
        .isBetween(SHORT_MILLIS - 100, 2_000L);

    int closedPort;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      closedPort = socket.getLocalPort();
    }
    AdminApiHttp nowhere = client("http://127.0.0.1:" + closedPort, USUAL_MILLIS);
    try {
      ToolFailure refused =
          catchThrowableOfType(
              ToolFailure.class,
              () -> nowhere.send(AdminApiHttp.call(AdminEndpoint.ME), token(subject)));
      assertThat(refused.code()).isEqualTo(ToolErrorCode.BACKEND_UNAVAILABLE);
      String id = "i".repeat(100);
      catchThrowableOfType(
          ToolFailure.class,
          () -> nowhere.send(AdminApiHttp.call(AdminEndpoint.RULE).id(id), token(subject)));
      assertThat(output.getAll())
          .contains("The Admin API gave no answer in time for GET /api/rules/{id}, cause ")
          .doesNotContain(id);
    } finally {
      nowhere.close();
    }
    assertThat(output.getAll())
        .contains("The Admin API gave no answer in time for GET /api/me, cause ConnectException");
    assertThat(output.getAll()).doesNotContain(token(subject));
  }

  @Test
  void aPostIsSentOnceMoreWhenTheKeptConnectionIsClosedWithoutAnAnswer() throws Exception {
    RawAdminApi.Script closedWhenUsedAgain =
        (number, out) -> {
          if (number == 1) {
            RawAdminApi.write(out, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}");
          }
          return number == 1;
        };
    try (RawAdminApi raw = new RawAdminApi(closedWhenUsedAgain);
        AdminApiHttp http = client(raw.baseUrl(), USUAL_MILLIS)) {
      for (int call = 1; call <= 4; call++) {
        assertThat(http.send(simulate(), token("http-raw")).status()).isEqualTo(200);
      }
      assertThat(raw.requests()).as("one for the first call, two for each later one").isEqualTo(7);
    }
  }

  @Test
  void aPostIsSentTwiceAtMostAndOnlyWhenItWasLostAtOnce() throws Exception {
    assertThat(requestsOfAFailedPost(USUAL_MILLIS, (number, out) -> false))
        .as("every connection is closed without an answer")
        .isEqualTo(2);
    assertThat(
            requestsOfAFailedPost(
                USUAL_MILLIS,
                (number, out) -> {
                  Thread.sleep(1_200);
                  return false;
                }))
        .as("closed without an answer after more than a second")
        .isEqualTo(1);
    assertThat(
            requestsOfAFailedPost(
                SHORT_MILLIS,
                (number, out) -> {
                  Thread.sleep(USUAL_MILLIS);
                  return false;
                }))
        .as("no answer within the time limit")
        .isEqualTo(1);
    for (int length : new int[] {3, MAX_BYTES + 1}) {
      assertThat(
              requestsOfAFailedPost(
                  USUAL_MILLIS,
                  (number, out) -> {
                    RawAdminApi.write(
                        out, "HTTP/1.1 200 OK\r\nContent-Length: " + length + "\r\n\r\n{}");
                    return false;
                  }))
          .as("closed after two of %d bytes", length)
          .isEqualTo(1);
    }
  }

  @Test
  void onlyAPostThatWasSentAndLostIsSentAgain() {
    IOException lost = new IOException("header parser received no bytes");
    assertThat(tries(HttpMethod.POST, lost)).isEqualTo(2);
    assertThat(tries(HttpMethod.GET, lost)).isEqualTo(1);
    assertThat(tries(HttpMethod.POST, new ConnectException("refused"))).isEqualTo(1);
    Thread.currentThread().interrupt();
    try {
      assertThat(tries(HttpMethod.POST, lost)).as("the caller was interrupted").isEqualTo(1);
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void aTokenThatCannotBeABearerIsNeverSentAndNeverLogged(CapturedOutput output) {
    int before = STUB.requests().size();
    for (String token : new String[] {null, "", "two words", "line\nbreak", "quo\"te", "한글"}) {
      ToolFailure failure =
          catchThrowableOfType(
              ToolFailure.class, () -> HTTP.send(AdminApiHttp.call(AdminEndpoint.ME), token));
      assertThat(failure.code()).isEqualTo(ToolErrorCode.BACKEND_ERROR);
      assertThat(failure.getMessage())
          .isEqualTo("The server is not set up correctly. An operator has to check its log.");
    }
    assertThat(STUB.requests()).hasSize(before);
    assertThat(output.getAll())
        .contains("The exchanged token is not a bearer token that can be sent in a header")
        .doesNotContain("two words", "quo\"te");
  }
}
