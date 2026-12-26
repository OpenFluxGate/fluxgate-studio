package org.fluxgate.studio.mcp.upstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.function.BooleanSupplier;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.support.UpstreamOutcomeChecks;
import org.fluxgate.studio.mcp.tool.ToolErrorCode;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The bound on large answers of the Admin API, with a client whose numbers of places the test
 * chooses. A test that needs a waiting call asks the places who waits, so no test needs a load.
 */
@ExtendWith(OutputCaptureExtension.class)
class LargeAnswerPlacesTest {

  private static final int SMALL_BYTES = 128 * 1024;
  private static final int LARGE_BYTES = SMALL_BYTES + 1;
  private static final int MAX_BYTES = 512 * 1024;
  private static final long MEGABYTE = 1024 * 1024;
  private static final Duration USUAL = Duration.ofSeconds(20);
  private static final Duration SHORT = Duration.ofSeconds(1);

  private static LargeAnswerPlaces places(int texts, int trees) {
    return new LargeAnswerPlaces(new Semaphore(texts, true), new Semaphore(trees, true));
  }

  private static AdminApiHttp client(RawAdminApi api, LargeAnswerPlaces places, Duration limit) {
    return new AdminApiHttp(
        new StudioMcpProperties.AdminApi(api.baseUrl(), Duration.ofSeconds(2), limit, MAX_BYTES),
        JsonMapper.builder().build(),
        Clock.systemUTC(),
        places);
  }

  // A negative length is not announced. The end of the connection is the end of the answer then.
  private static RawAdminApi answering(String status, int length, String body) throws IOException {
    String announced = length < 0 ? "Connection: close" : "Content-Length: " + length;
    String answer = "HTTP/1.1 " + status + "\r\n" + announced + "\r\n\r\n" + body;
    return new RawAdminApi(
        (number, out) -> {
          RawAdminApi.write(out, answer);
          return length == body.length();
        });
  }

  private static RawAdminApi answering(String body) throws IOException {
    return answering("200 OK", body.length(), body);
  }

  private static String json(int bytes) {
    return "\"" + "x".repeat(bytes - 2) + "\"";
  }

  private static JsonNode send(AdminApiHttp http) {
    return http.send(AdminApiHttp.call(AdminEndpoint.ME), "token").value();
  }

  private static ToolFailure failure(AdminApiHttp http) {
    return catchThrowableOfType(ToolFailure.class, () -> send(http));
  }

  private static void assertNoAnswerInTime(ToolFailure failure) {
    assertThat(failure).isNotNull();
    assertThat(failure.code()).isEqualTo(ToolErrorCode.BACKEND_UNAVAILABLE);
    assertThat(failure.getMessage()).isEqualTo("The Studio Admin API did not answer in time.");
  }

  private static void assertFree(LargeAnswerPlaces places, int texts, int trees) {
    assertThat(places.texts().availablePermits()).as("free places for texts").isEqualTo(texts);
    assertThat(places.trees().availablePermits()).as("free places for trees").isEqualTo(trees);
  }

  private static void await(String what, BooleanSupplier reached) throws InterruptedException {
    for (int i = 0; i < 1000 && !reached.getAsBoolean(); i++) {
      Thread.sleep(10);
    }
    assertThat(reached.getAsBoolean()).as(what).isTrue();
  }

  @Test
  void theNumbersOfPlacesFollowTheHeapAndTheSizeLimit() {
    int usualLimit = (int) (8 * MEGABYTE);
    assertFree(LargeAnswerPlaces.forHeap(256 * MEGABYTE, usualLimit), 4, 1);
    assertFree(LargeAnswerPlaces.forHeap(512 * MEGABYTE, usualLimit), 8, 2);
    assertFree(LargeAnswerPlaces.forHeap(1024 * MEGABYTE, usualLimit), 16, 5);
    assertFree(LargeAnswerPlaces.forHeap(512 * MEGABYTE, (int) MEGABYTE), 64, 21);
    assertFree(LargeAnswerPlaces.forHeap(32 * MEGABYTE, usualLimit), 1, 1);
    assertFree(LargeAnswerPlaces.forHeap(256 * MEGABYTE, Integer.MAX_VALUE), 1, 1);
    assertFree(LargeAnswerPlaces.forHeap(Long.MAX_VALUE, 1), Integer.MAX_VALUE, Integer.MAX_VALUE);
  }

  @Test
  void theCallThatWaitsLongestGetsTheNextPlace() {
    LargeAnswerPlaces places = LargeAnswerPlaces.forHeap(256 * MEGABYTE, (int) MEGABYTE);
    assertThat(places.texts().isFair()).isTrue();
    assertThat(places.trees().isFair()).isTrue();
  }

  @Test
  void anAnswerOf128KilobytesNeedsNoPlace() throws Exception {
    try (RawAdminApi api = answering(json(SMALL_BYTES));
        AdminApiHttp http = client(api, places(0, 0), USUAL)) {
      assertThat(send(http).stringValue()).hasSize(SMALL_BYTES - 2);
    }
  }

  @Test
  void aLargeAnswerThatIsReturnedGivesBothPlacesBack() throws Exception {
    LargeAnswerPlaces places = places(1, 1);
    try (RawAdminApi api = answering(json(LARGE_BYTES));
        AdminApiHttp http = client(api, places, USUAL)) {
      assertThat(send(http).stringValue()).hasSize(LARGE_BYTES - 2);
    }
    assertFree(places, 1, 1);
  }

  // One call whose large answer ends in a failure with this sentence holds nothing after it.
  private static void assertGivesPlacesBack(RawAdminApi api, String message) throws IOException {
    LargeAnswerPlaces places = places(1, 1);
    try (api;
        AdminApiHttp http = client(api, places, USUAL)) {
      assertThat(failure(http).getMessage()).isEqualTo(message);
    }
    assertFree(places, 1, 1);
  }

  @Test
  void everyFailureOfALargeAnswerGivesBothPlacesBack() throws Exception {
    String text = "x".repeat(LARGE_BYTES);
    String refusal = "{\"status\":403,\"message\":\"" + text + "\"}";
    assertGivesPlacesBack(
        answering("200 OK", LARGE_BYTES + 1, text), "The Studio Admin API did not answer in time.");
    assertGivesPlacesBack(
        answering("200 OK", -1, json(MAX_BYTES + 1)),
        "The answer of the Studio Admin API is larger than this server accepts. An operator has to"
            + " raise the limit.");
    assertGivesPlacesBack(
        answering("200 OK", LARGE_BYTES, text),
        "The Studio Admin API failed to answer the request.");
    assertGivesPlacesBack(
        answering("403 Forbidden", refusal.length(), refusal), UpstreamOutcomeChecks.MENU_OFF);
  }

  @Test
  void aLargeAnswerThatStopsHalfwayGivesItsPlaceBackWithTheTimeLimitOfTheCall() throws Exception {
    LargeAnswerPlaces places = places(1, 1);
    RawAdminApi.Script half =
        (number, out) -> {
          RawAdminApi.write(out, "HTTP/1.1 200 OK\r\nContent-Length: " + MAX_BYTES + "\r\n\r\n");
          RawAdminApi.write(out, "x".repeat(LARGE_BYTES));
          Thread.sleep(USUAL);
          return false;
        };
    try (RawAdminApi api = new RawAdminApi(half);
        AdminApiHttp http = client(api, places, SHORT);
        ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<ToolFailure> reading = callers.submit(() -> failure(http));
      await("the call has a place for its text", () -> places.texts().availablePermits() == 0);

      assertNoAnswerInTime(reading.get());
    }
    assertFree(places, 1, 1);
  }

  @Test
  void aCallThatGetsNoPlaceForItsTextEndsWithItsTimeLimit(CapturedOutput output) throws Exception {
    LargeAnswerPlaces places = places(0, 1);
    try (RawAdminApi api = answering(json(LARGE_BYTES));
        AdminApiHttp http = client(api, places, SHORT)) {
      long started = System.nanoTime();
      ToolFailure failure = failure(http);
      Duration taken = Duration.ofNanos(System.nanoTime() - started);

      assertNoAnswerInTime(failure);
      assertThat(taken).isBetween(SHORT, SHORT.plusSeconds(5));
    }
    assertFree(places, 0, 1);
    assertThat(output.getAll().lines().filter(line -> line.contains("WARN")))
        .singleElement()
        .asString()
        .contains("No place became free in time for the large answer to GET /api/me");
  }

  @Test
  void aCallThatHoldsATextAndGetsNoPlaceForItsTreeGivesTheTextPlaceBack() throws Exception {
    LargeAnswerPlaces places = places(1, 0);
    try (RawAdminApi api = answering(json(LARGE_BYTES));
        AdminApiHttp http = client(api, places, SHORT);
        ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<ToolFailure> waiting = callers.submit(() -> failure(http));
      await("the call waits for a tree", () -> places.trees().getQueueLength() == 1);
      assertFree(places, 0, 0);

      assertNoAnswerInTime(waiting.get());
    }
    assertFree(places, 1, 0);
  }

  @Test
  void callsThatWaitForEachOtherAllFinishOnceTheirPlaceIsFree() throws Exception {
    LargeAnswerPlaces places = places(1, 1);
    places.trees().acquire();
    try (RawAdminApi api = answering(json(LARGE_BYTES));
        AdminApiHttp http = client(api, places, USUAL);
        ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<JsonNode> first = callers.submit(() -> send(http));
      await("the first call waits for a tree", () -> places.trees().getQueueLength() == 1);
      Future<JsonNode> second = callers.submit(() -> send(http));
      await("the second call waits for a text", () -> places.texts().getQueueLength() == 1);

      places.trees().release();

      assertThat(first.get().stringValue()).hasSize(LARGE_BYTES - 2);
      assertThat(second.get().stringValue()).hasSize(LARGE_BYTES - 2);
    }
    assertFree(places, 1, 1);
  }

  @Test
  void anInterruptedCallStopsWaitingAtOnceAndGivesItsPlaceBack() throws Exception {
    LargeAnswerPlaces places = places(1, 0);
    try (RawAdminApi api = answering(json(LARGE_BYTES));
        AdminApiHttp http = client(api, places, USUAL)) {
      boolean[] stillInterrupted = new boolean[1];
      ToolFailure[] seen = new ToolFailure[1];
      Thread caller =
          Thread.ofVirtual()
              .start(
                  () -> {
                    seen[0] = failure(http);
                    stillInterrupted[0] = Thread.currentThread().isInterrupted();
                  });
      await("the call waits for a tree", () -> places.trees().getQueueLength() == 1);

      caller.interrupt();

      assertThat(caller.join(Duration.ofSeconds(10))).as("the call ended").isTrue();
      assertNoAnswerInTime(seen[0]);
      assertThat(stillInterrupted[0]).as("the interruption is passed on").isTrue();
    }
    assertFree(places, 1, 0);
  }
}
