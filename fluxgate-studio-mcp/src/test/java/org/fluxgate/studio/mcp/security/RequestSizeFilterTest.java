package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** The size filter alone, with requests that announce a length and requests that do not. */
class RequestSizeFilterTest {

  /** A body of this size takes every block that all bodies share, and leaves none. */
  private static final int WHOLE_STOCK = 201 * 4096;

  private static final FilterChain READS_THE_BODY =
      (request, answer) -> request.getInputStream().readAllBytes();

  private final RequestSizeFilter filter = new RequestSizeFilter(10);
  private final RequestSizeFilter largeBodies = new RequestSizeFilter(WHOLE_STOCK);

  /** A request whose body length is not announced, as with chunked transfer. */
  private static MockHttpServletRequest unannounced(String body) {
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/mcp") {
          @Override
          public long getContentLengthLong() {
            return -1;
          }

          @Override
          public int getContentLength() {
            return -1;
          }
        };
    request.setContent(body.getBytes(StandardCharsets.UTF_8));
    return request;
  }

  private static MockHttpServletRequest announced(String body) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
    request.setContent(body.getBytes(StandardCharsets.UTF_8));
    return request;
  }

  private static int statusOf(
      RequestSizeFilter filter, MockHttpServletRequest request, FilterChain chain)
      throws IOException, ServletException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, chain);
    return response.getStatus();
  }

  private static MockHttpServletRequest announced(int bytes) {
    return announced("a".repeat(bytes));
  }

  private static MockHttpServletRequest unannounced(int bytes) {
    return unannounced("a".repeat(bytes));
  }

  @Test
  void anAnnouncedLengthOverTheLimitIsRefusedWithoutCallingTheChain() throws Exception {
    AtomicInteger chainCalls = new AtomicInteger();
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(
        announced("12345678901"), response, (request, answer) -> chainCalls.incrementAndGet());
    assertThat(response.getStatus()).isEqualTo(413);
    assertThat(chainCalls).hasValue(0);
  }

  @Test
  void anAnnouncedLengthInsideTheLimitPassesTheRequestOnUnchanged() throws Exception {
    MockHttpServletRequest request = announced("1234567890");
    AtomicReference<Object> seen = new AtomicReference<>();
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, (passed, answer) -> seen.set(passed));
    assertThat(seen.get()).isSameAs(request);
    assertThat(response.getStatus()).isEqualTo(200);
  }

  @Test
  void aBodyWithoutLengthIsRefusedAtTheByteThatPassesTheLimit() throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicInteger read = new AtomicInteger();
    FilterChain chain =
        (request, answer) -> {
          var stream = request.getInputStream();
          while (stream.read() >= 0) {
            read.incrementAndGet();
          }
        };
    filter.doFilter(unannounced("12345678901"), response, chain);
    assertThat(response.getStatus()).isEqualTo(413);
    assertThat(read).hasValue(10);
  }

  @Test
  void aBodyWithoutLengthIsRefusedWhenItIsReadInBlocks() throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain =
        (request, answer) -> {
          answer.getWriter().write("partial answer of the handler");
          request.getInputStream().readAllBytes();
        };
    filter.doFilter(unannounced("a".repeat(500)), response, chain);
    assertThat(response.getStatus()).isEqualTo(413);
    assertThat(response.getContentAsString()).isEmpty();
  }

  /** What the rules for browsers wrote further inside is gone with the rest of the answer. */
  @Test
  void aPageCanReadTheRefusalThatReplacesTheAnswerOfTheChain() throws Exception {
    MockHttpServletRequest request = unannounced("a".repeat(500));
    request.addHeader("Origin", "https://studio.fluxgate.test");
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, READS_THE_BODY);
    assertThat(response.getStatus()).isEqualTo(413);
    assertThat(response.getHeader("Access-Control-Allow-Origin"))
        .isEqualTo("https://studio.fluxgate.test");
    assertThat(response.getHeader("Retry-After")).isNull();
  }

  @Test
  void aBodyWithoutLengthIsRefusedWhenItIsReadAsText() throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain =
        (request, answer) -> {
          HttpServletRequest http = (HttpServletRequest) request;
          assertThat(http.getReader()).isSameAs(http.getReader());
          http.getReader().lines().count();
        };
    filter.doFilter(unannounced("a".repeat(500)), response, chain);
    assertThat(response.getStatus()).isEqualTo(413);
  }

  @Test
  void aHandlerThatSwallowsTheFailureStillEndsWith413() throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain =
        (request, answer) -> {
          try {
            request.getInputStream().readAllBytes();
          } catch (IOException e) {
            ((jakarta.servlet.http.HttpServletResponse) answer).setStatus(400);
            answer.getWriter().write("the handler made its own answer");
          }
        };
    filter.doFilter(unannounced("a".repeat(500)), response, chain);
    assertThat(response.getStatus()).isEqualTo(413);
    assertThat(response.getContentAsString()).isEmpty();
  }

  @Test
  void aBodyWithoutLengthInsideTheLimitIsReadCompletely() throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicReference<String> seen = new AtomicReference<>();
    FilterChain chain =
        (request, answer) -> {
          var stream = request.getInputStream();
          assertThat(request.getInputStream()).isSameAs(stream);
          seen.set(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
          assertThat(stream.isFinished()).isTrue();
          stream.close();
        };
    filter.doFilter(unannounced("1234567890"), response, chain);
    assertThat(seen.get()).isEqualTo("1234567890");
    assertThat(response.getStatus()).isEqualTo(200);
  }

  @Test
  void aFailureOfTheHandlerThatHasNothingToDoWithTheSizeIsPassedOn() {
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain =
        (request, answer) -> {
          throw new ServletException("another failure");
        };
    assertThatThrownBy(() -> filter.doFilter(unannounced("12345"), response, chain))
        .isInstanceOf(ServletException.class);
    assertThat(response.getStatus()).isEqualTo(200);
  }

  @Test
  void anAnswerThatIsAlreadyOnItsWayIsNotChanged() throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain =
        (request, answer) -> {
          ((jakarta.servlet.http.HttpServletResponse) answer).setStatus(202);
          answer.flushBuffer();
          request.getInputStream().readAllBytes();
        };
    filter.doFilter(unannounced("a".repeat(500)), response, chain);
    assertThat(response.getStatus()).isEqualTo(202);
  }

  @Test
  void onlyAPostMayCarryABody() throws Exception {
    for (String method : List.of("GET", "HEAD", "PUT", "PATCH", "DELETE", "OPTIONS")) {
      MockHttpServletRequest announced = new MockHttpServletRequest(method, "/actuator/health");
      announced.setContent(new byte[1]);
      MockHttpServletRequest inChunks = new MockHttpServletRequest(method, "/actuator/health");
      inChunks.addHeader("Transfer-Encoding", "chunked");
      for (MockHttpServletRequest request : List.of(announced, inChunks)) {
        AtomicInteger chainCalls = new AtomicInteger();
        assertThat(statusOf(filter, request, (passed, answer) -> chainCalls.incrementAndGet()))
            .as(method)
            .isEqualTo(413);
        assertThat(chainCalls).as(method).hasValue(0);
      }

      MockHttpServletRequest empty = new MockHttpServletRequest(method, "/actuator/health");
      empty.setContent(new byte[0]);
      MockHttpServletRequest without = new MockHttpServletRequest(method, "/actuator/health");
      for (MockHttpServletRequest request : List.of(empty, without)) {
        assertThat(statusOf(filter, request, (passed, answer) -> {})).as(method).isEqualTo(200);
      }
    }
  }

  @Test
  void allBodiesShareAStockAndTheFirstBlockOfEachIsFree() throws Exception {
    AtomicInteger chainCalls = new AtomicInteger();
    FilterChain whileTheStockIsTaken =
        (request, answer) -> {
          for (MockHttpServletRequest second : List.of(announced(4097), unannounced(4097))) {
            second.addHeader("Origin", "https://studio.fluxgate.test");
            MockHttpServletResponse refused = new MockHttpServletResponse();
            largeBodies.doFilter(
                second,
                refused,
                (body, started) -> {
                  started.getWriter().write("partial answer of the handler");
                  READS_THE_BODY.doFilter(body, started);
                });
            assertThat(refused.getStatus()).isEqualTo(503);
            assertThat(refused.getHeader("Retry-After")).isEqualTo("1");
            assertThat(refused.getHeader("Access-Control-Allow-Origin"))
                .isEqualTo("https://studio.fluxgate.test");
            assertThat(refused.getContentAsString()).isEmpty();
          }
          for (MockHttpServletRequest small : List.of(announced(4096), unannounced(4096))) {
            assertThat(statusOf(largeBodies, small, READS_THE_BODY)).isEqualTo(200);
          }
          chainCalls.incrementAndGet();
        };

    assertThat(statusOf(largeBodies, announced(WHOLE_STOCK), whileTheStockIsTaken)).isEqualTo(200);
    assertThat(chainCalls).hasValue(1);
  }

  @Test
  void aBodyWithoutLengthTakesItsBlocksWhileItIsRead() throws Exception {
    FilterChain halfOfTheBody =
        (request, answer) -> {
          request.getInputStream().readNBytes(100 * 4096);
          MockHttpServletRequest other = announced(102 * 4096);
          assertThat(statusOf(largeBodies, other, READS_THE_BODY))
              .as("101 of 200 blocks")
              .isEqualTo(200);
          request.getInputStream().readNBytes(4096);
          assertThat(statusOf(largeBodies, other, READS_THE_BODY))
              .as("one block less")
              .isEqualTo(503);
        };
    assertThat(statusOf(largeBodies, unannounced(WHOLE_STOCK), halfOfTheBody)).isEqualTo(200);
  }

  // The body that comes afterwards needs the whole stock, so one lost block would refuse it.
  @Test
  void everyBlockComesBackWhateverBecomesOfTheRequest() throws Exception {
    Map<String, FilterChain> outcomes = new LinkedHashMap<>();
    outcomes.put("a body that is read", READS_THE_BODY);
    outcomes.put("a body that nobody reads", (request, answer) -> {});
    outcomes.put(
        "a failure behind the filter",
        (request, answer) -> {
          READS_THE_BODY.doFilter(request, answer);
          throw new ServletException("failed");
        });
    outcomes.put(
        "an error behind the filter",
        (request, answer) -> {
          READS_THE_BODY.doFilter(request, answer);
          throw new StackOverflowError();
        });
    for (Map.Entry<String, FilterChain> outcome : outcomes.entrySet()) {
      for (MockHttpServletRequest request :
          List.of(announced(50_000), unannounced(50_000), unannounced(WHOLE_STOCK + 1))) {
        try {
          largeBodies.doFilter(request, new MockHttpServletResponse(), outcome.getValue());
        } catch (ServletException | StackOverflowError expected) {
          // The failure belongs to the outcome.
        }
        assertThat(statusOf(largeBodies, announced(WHOLE_STOCK), READS_THE_BODY))
            .as("after %s", outcome.getKey())
            .isEqualTo(200);
      }
    }

    FilterChain refusesOthers =
        (request, answer) -> {
          assertThat(statusOf(largeBodies, announced(50_000), READS_THE_BODY)).isEqualTo(503);
          assertThat(statusOf(largeBodies, unannounced(50_000), READS_THE_BODY)).isEqualTo(503);
        };
    statusOf(largeBodies, announced(WHOLE_STOCK), refusesOthers);
    assertThat(statusOf(largeBodies, announced(WHOLE_STOCK), READS_THE_BODY))
        .as("after refusals")
        .isEqualTo(200);
  }

  @Test
  void theStockAlwaysHasRoomForOneBodyOfTheLargestAllowedSize() throws Exception {
    int limit = 500 * 4096;
    RequestSizeFilter filter = new RequestSizeFilter(limit);
    assertThat(statusOf(filter, announced(limit), READS_THE_BODY)).isEqualTo(200);
    assertThat(statusOf(filter, unannounced(limit), READS_THE_BODY)).isEqualTo(200);
  }
}
