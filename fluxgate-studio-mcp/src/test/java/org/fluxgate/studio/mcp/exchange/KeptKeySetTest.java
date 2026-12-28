package org.fluxgate.studio.mcp.exchange;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.JWKSetUnavailableException;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * Every state of the kept key set, with a time that the test moves. The time starts right below the
 * largest number, so each test also crosses the point where the number overflows.
 */
@Timeout(20)
@ExtendWith(OutputCaptureExtension.class)
class KeptKeySetTest {

  private static final Duration LONGEST_FETCH = Duration.ofSeconds(10);
  private static final Duration A_NANOSECOND = Duration.ofNanos(1);

  private static JWK first;
  private static JWK second;

  private final AtomicLong nanos = new AtomicLong(Long.MAX_VALUE - 1000);
  private final AtomicInteger fetches = new AtomicInteger();
  private volatile JWKSet published = new JWKSet(first);
  private volatile Duration fetchTakes = Duration.ZERO;
  private volatile boolean failing;
  private volatile boolean broken;
  private volatile CountDownLatch answer = new CountDownLatch(0);

  private final KeptKeySet keys = new KeptKeySet(this::fetch, LONGEST_FETCH, nanos::get);

  @BeforeAll
  static void makeKeys() throws Exception {
    first = new RSAKeyGenerator(2048).keyID("first").generate().toPublicJWK();
    second = new RSAKeyGenerator(2048).keyID("second").generate().toPublicJWK();
  }

  @AfterEach
  void letEveryFetchEnd() {
    answer.countDown();
  }

  private JWKSet fetch() throws IOException {
    fetches.incrementAndGet();
    try {
      answer.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
    pass(fetchTakes);
    if (failing) {
      throw new IOException("the key set address answered with status 500");
    }
    if (broken) {
      throw new IllegalStateException("something unexpected");
    }
    return published;
  }

  private void pass(Duration time) {
    nanos.addAndGet(time.toNanos());
  }

  private static JWKSelector wanted(String id) {
    return new JWKSelector(new JWKMatcher.Builder().keyID(id).build());
  }

  private List<JWK> select(String id) throws Exception {
    return keys.get(wanted(id), null);
  }

  private void assertUnavailable(String id) {
    assertThatThrownBy(() -> select(id)).as(id).isInstanceOf(JWKSetUnavailableException.class);
  }

  /** Makes a request on a thread of its own and comes back when that thread waits. */
  private Future<List<JWK>> waiting(String id) throws Exception {
    FutureTask<List<JWK>> request = new FutureTask<>(() -> select(id));
    Thread thread = Thread.ofPlatform().daemon().start(request);
    for (int i = 0; i < 10_000 && thread.getState() != Thread.State.TIMED_WAITING; i++) {
      Thread.sleep(1);
    }
    assertThat(thread.getState()).isEqualTo(Thread.State.TIMED_WAITING);
    return request;
  }

  private static List<JWK> result(Future<List<JWK>> request) throws Exception {
    return request.get(10, TimeUnit.SECONDS);
  }

  @Test
  void aSetIsUsedForFiveMinutesWithoutAskingAndThenReplaced() throws Exception {
    assertThat(select("first")).containsExactly(first);
    published = new JWKSet(second);
    pass(Duration.ofMinutes(5).minus(A_NANOSECOND));
    assertThat(select("first")).containsExactly(first);
    assertThat(fetches).hasValue(1);

    pass(A_NANOSECOND);
    assertThat(select("first")).as("a key that was withdrawn").isEmpty();
    assertThat(select("second")).containsExactly(second);
    assertThat(fetches).hasValue(2);
  }

  @Test
  void aNewKeyIsFetchedAtOnceUnlessAFetchEndedInTheLastFiveSeconds() throws Exception {
    assertThat(select("first")).hasSize(1);
    published = new JWKSet(List.of(first, second));
    pass(Duration.ofSeconds(5).minus(A_NANOSECOND));
    assertThat(select("second")).isEmpty();
    assertThat(fetches).hasValue(1);

    pass(A_NANOSECOND);
    assertThat(select("second")).containsExactly(second);
    assertThat(fetches).hasValue(2);
  }

  @Test
  void unknownKeysCauseOneFetchPerPauseHoweverManyArrive() throws Exception {
    assertThat(select("first")).hasSize(1);
    for (int expected = 2; expected <= 4; expected++) {
      pass(Duration.ofSeconds(5));
      for (int i = 0; i < 500; i++) {
        assertThat(select("unknown-" + i)).isEmpty();
      }
      assertThat(fetches).hasValue(expected);
    }
  }

  @Test
  void thePauseStartsWhenAFetchEnds() throws Exception {
    fetchTakes = Duration.ofSeconds(4);
    assertThat(select("unknown")).isEmpty();
    pass(Duration.ofSeconds(5).minus(A_NANOSECOND));
    assertThat(select("unknown")).isEmpty();
    assertThat(fetches).hasValue(1);

    pass(A_NANOSECOND);
    assertThat(select("unknown")).isEmpty();
    assertThat(fetches).hasValue(2);
  }

  @Test
  void knownKeysStayInUseForOneHourWhileTheAddressFails() throws Exception {
    assertThat(select("first")).hasSize(1);
    failing = true;
    pass(Duration.ofMinutes(5));
    for (int i = 0; i < 100; i++) {
      assertThat(select("first")).hasSize(1);
    }
    assertThat(fetches).as("one try per pause").hasValue(2);

    pass(Duration.ofMinutes(55).minus(A_NANOSECOND));
    assertThat(select("first")).hasSize(1);
    pass(A_NANOSECOND);
    assertUnavailable("first");

    failing = false;
    pass(Duration.ofSeconds(5));
    assertThat(select("first")).hasSize(1);
  }

  @Test
  void nothingIsSaidAboutAnUnknownKeyUntilAFetchWorksAgain() throws Exception {
    assertThat(select("first")).hasSize(1);
    failing = true;
    pass(Duration.ofSeconds(5));
    assertUnavailable("second");
    failing = false;
    assertUnavailable("second");
    assertThat(fetches).as("the second request came inside the pause").hasValue(2);

    pass(Duration.ofSeconds(5));
    assertThat(select("second")).as("a fresh set does not hold it").isEmpty();
    assertThat(fetches).hasValue(3);
  }

  @Test
  void aStartDuringAnOutageRecoversAfterThePause() throws Exception {
    failing = true;
    for (int i = 0; i < 10; i++) {
      assertUnavailable("first");
    }
    assertThat(fetches).hasValue(1);
    failing = false;
    pass(Duration.ofSeconds(5));
    assertThat(select("first")).hasSize(1);
  }

  @Test
  void aSetThatNobodyAskedForInALongTimeIsNotUsedAnyMore() throws Exception {
    assertThat(select("first")).hasSize(1);
    published = new JWKSet(second);
    pass(Duration.ofDays(3));
    assertThat(select("first")).isEmpty();
    assertThat(select("second")).hasSize(1);
    assertThat(fetches).hasValue(2);
  }

  @Test
  void aKnownKeyNeverWaitsForTheFetchOfAnotherRequest() throws Exception {
    assertThat(select("first")).hasSize(1);
    published = new JWKSet(List.of(first, second));
    pass(Duration.ofMinutes(5));
    answer = new CountDownLatch(1);
    Future<List<JWK>> fetching = waiting("second");

    long from = System.nanoTime();
    for (int i = 0; i < 20; i++) {
      assertThat(select("first")).hasSize(1);
    }
    assertThat(Duration.ofNanos(System.nanoTime() - from)).isLessThan(Duration.ofSeconds(5));

    answer.countDown();
    assertThat(result(fetching)).containsExactly(second);
    assertThat(fetches).hasValue(2);
  }

  @Test
  void anUnknownKeyWaitsForTheFetchUnderWayAndGetsItsResult() throws Exception {
    assertThat(select("first")).hasSize(1);
    published = new JWKSet(List.of(first, second));
    pass(Duration.ofSeconds(5));
    answer = new CountDownLatch(1);
    Future<List<JWK>> fetching = waiting("second");
    Future<List<JWK>> rotated = waiting("second");
    Future<List<JWK>> unknown = waiting("unknown");

    answer.countDown();
    assertThat(result(fetching)).containsExactly(second);
    assertThat(result(rotated)).containsExactly(second);
    assertThat(result(unknown)).isEmpty();
    assertThat(fetches).hasValue(2);
  }

  @Test
  void anUnknownKeyGivesUpEarlyWhenTheFetchUnderWayIsSlow() throws Exception {
    assertThat(select("first")).hasSize(1);
    pass(Duration.ofSeconds(5));
    answer = new CountDownLatch(1);
    Future<List<JWK>> fetching = waiting("unknown");

    long from = System.nanoTime();
    assertUnavailable("unknown");
    assertThat(Duration.ofNanos(System.nanoTime() - from))
        .as("half a second and not the time of a whole fetch")
        .isBetween(Duration.ofMillis(450), Duration.ofSeconds(5));

    answer.countDown();
    assertThat(result(fetching)).isEmpty();
  }

  @Test
  void whileNobodyCanBeServedEveryRequestWaitsForTheOneFetch() throws Exception {
    for (String state : List.of("nothing was ever kept", "the kept set is too old")) {
      int before = fetches.get();
      answer = new CountDownLatch(1);
      List<Future<List<JWK>>> requests = new ArrayList<>();
      for (int i = 0; i < 20; i++) {
        requests.add(waiting("first"));
      }
      Thread.sleep(700);
      answer.countDown();
      for (Future<List<JWK>> request : requests) {
        assertThat(result(request)).as(state).containsExactly(first);
      }
      assertThat(fetches).as(state).hasValue(before + 1);
      pass(Duration.ofHours(1));
    }
  }

  @Test
  void whenTheOneFetchFailsNobodyWhoWaitedForItTriesAgain() throws Exception {
    failing = true;
    answer = new CountDownLatch(1);
    List<Future<List<JWK>>> requests = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      requests.add(waiting("first"));
    }
    answer.countDown();
    for (Future<List<JWK>> request : requests) {
      assertThatThrownBy(() -> result(request))
          .hasCauseInstanceOf(JWKSetUnavailableException.class);
    }
    assertThat(fetches).hasValue(1);
  }

  @Test
  void nobodyWaitsMuchLongerThanOneFetchCanTake() throws Exception {
    KeptKeySet quick = new KeptKeySet(this::fetch, Duration.ofMillis(100), nanos::get);
    answer = new CountDownLatch(1);
    FutureTask<List<JWK>> fetching = new FutureTask<>(() -> quick.get(wanted("first"), null));
    Thread.ofPlatform().daemon().start(fetching);
    for (int i = 0; i < 10_000 && fetches.get() == 0; i++) {
      Thread.sleep(1);
    }

    long from = System.nanoTime();
    assertThatThrownBy(() -> quick.get(wanted("first"), null))
        .isInstanceOf(JWKSetUnavailableException.class);
    assertThat(Duration.ofNanos(System.nanoTime() - from))
        .isBetween(Duration.ofMillis(550), Duration.ofSeconds(5));

    answer.countDown();
    assertThat(result(fetching)).containsExactly(first);
  }

  @Test
  void anInterruptedRequestDoesNotFetchAndStaysInterrupted() throws Exception {
    Thread.currentThread().interrupt();
    assertUnavailable("first");
    assertThat(Thread.interrupted()).isTrue();
    assertThat(fetches).hasValue(0);

    assertThat(select("first")).hasSize(1);
    pass(Duration.ofMinutes(5));
    Thread.currentThread().interrupt();
    assertThat(select("first")).as("a known key is not affected").hasSize(1);
    assertThat(Thread.interrupted()).isTrue();
  }

  @Test
  void everyFailedFetchWritesOneWarningAndNoStackTrace(CapturedOutput output) throws Exception {
    failing = true;
    for (int i = 0; i < 5; i++) {
      assertUnavailable("first");
    }
    failing = false;
    pass(Duration.ofSeconds(5));
    assertThat(select("first")).hasSize(1);
    broken = true;
    pass(Duration.ofMinutes(5));
    for (int i = 0; i < 5; i++) {
      assertThat(select("first")).hasSize(1);
    }
    assertThat(fetches).hasValue(3);

    List<String> lines =
        output.getAll().lines().filter(line -> line.contains("signing keys")).toList();
    assertThat(lines).hasSize(2).allMatch(line -> line.contains("WARN"));
    assertThat(lines.get(0))
        .endsWith(
            "The signing keys could not be fetched, the key set address answered with status 500."
                + " No token can be checked until this works");
    assertThat(lines.get(1))
        .endsWith(
            "The signing keys could not be fetched, something unexpected."
                + " The known keys stay in use for now");
    assertThat(output.getAll()).doesNotContain("\tat ", "IOException", "IllegalStateException");
  }
}
