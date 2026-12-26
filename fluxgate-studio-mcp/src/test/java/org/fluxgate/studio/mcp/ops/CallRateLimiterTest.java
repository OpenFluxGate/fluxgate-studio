package org.fluxgate.studio.mcp.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The fixed window of one minute per subject, with a clock that the test moves. */
class CallRateLimiterTest {

  /** A clock that stands still until a test moves it. */
  private static class MovableClock extends Clock {

    private final AtomicLong millis =
        new AtomicLong(Instant.parse("2026-12-25T00:00:00Z").toEpochMilli());

    void advanceMillis(long amount) {
      millis.addAndGet(amount);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(millis.get());
    }
  }

  /** Lets another thread run between one look at the clock and what is done with that time. */
  private static final class InterruptedClock extends MovableClock {

    private Thread inBetween;

    @Override
    public Instant instant() {
      Instant seen = super.instant();
      Thread other = inBetween;
      if (other != null) {
        inBetween = null;
        advanceMillis(5);
        other.start();
        try {
          other.join(200);
        } catch (InterruptedException stopped) {
          Thread.currentThread().interrupt();
        }
      }
      return seen;
    }
  }

  private final MovableClock clock = new MovableClock();

  @Test
  void theConfiguredNumberOfCallsPassesAndTheNextOneIsRefusedUntilTheWindowEnds() {
    CallRateLimiter limiter = new CallRateLimiter(3, clock);

    assertThat(limiter.tryAcquire("alice")).isZero();
    clock.advanceMillis(10_000);
    assertThat(limiter.tryAcquire("alice")).isZero();
    assertThat(limiter.tryAcquire("alice")).isZero();
    assertThat(limiter.tryAcquire("alice")).isEqualTo(50);
    clock.advanceMillis(49_001);
    assertThat(limiter.tryAcquire("alice")).isEqualTo(1);
    clock.advanceMillis(998);
    assertThat(limiter.tryAcquire("alice")).isEqualTo(1);
    clock.advanceMillis(1);
    assertThat(limiter.tryAcquire("alice")).as("a new window starts").isZero();
    assertThat(limiter.tryAcquire("alice")).isZero();
    assertThat(limiter.tryAcquire("alice")).isZero();
    assertThat(limiter.tryAcquire("alice")).isEqualTo(60);
  }

  @Test
  void theWindowIsFixedAndDoesNotSlideWithRefusedCalls() {
    CallRateLimiter limiter = new CallRateLimiter(1, clock);
    assertThat(limiter.tryAcquire("bob")).isZero();
    for (int second = 1; second < 60; second++) {
      clock.advanceMillis(1_000);
      assertThat(limiter.tryAcquire("bob")).isEqualTo(60 - second);
    }
    clock.advanceMillis(1_000);
    assertThat(limiter.tryAcquire("bob")).isZero();
  }

  @Test
  void everySubjectHasItsOwnBudget() {
    CallRateLimiter limiter = new CallRateLimiter(2, clock);
    assertThat(limiter.tryAcquire("alice")).isZero();
    assertThat(limiter.tryAcquire("alice")).isZero();
    assertThat(limiter.tryAcquire("alice")).isPositive();
    assertThat(limiter.tryAcquire("bob")).isZero();
    assertThat(limiter.tryAcquire("Alice")).isZero();
    assertThat(limiter.tryAcquire("alice ")).isZero();
  }

  @Test
  void aClockThatJumpsBackStartsANewWindowInsteadOfBlockingForever() {
    CallRateLimiter limiter = new CallRateLimiter(1, clock);
    assertThat(limiter.tryAcquire("carol")).isZero();
    clock.advanceMillis(-3_600_000);
    assertThat(limiter.tryAcquire("carol")).isZero();
    assertThat(limiter.tryAcquire("carol")).isEqualTo(60);
  }

  @Test
  void callsThatArriveTogetherAreCountedExactly() throws Exception {
    CallRateLimiter limiter = new CallRateLimiter(100, clock);
    ExecutorService pool = Executors.newFixedThreadPool(16);
    try {
      List<Future<Integer>> pending = new ArrayList<>();
      for (int i = 0; i < 400; i++) {
        Callable<Integer> call = () -> limiter.tryAcquire("dave");
        pending.add(pool.submit(call));
      }
      int allowed = 0;
      for (Future<Integer> future : pending) {
        if (future.get() == 0) {
          allowed++;
        }
      }
      assertThat(allowed).isEqualTo(100);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void aCallIsNeverCountedWithATimeFromBeforeOtherCallsWereCounted() throws Exception {
    InterruptedClock interrupted = new InterruptedClock();
    CallRateLimiter limiter = new CallRateLimiter(2, interrupted);
    AtomicInteger passed = new AtomicInteger();
    Runnable call =
        () -> {
          if (limiter.tryAcquire("erin") == 0) {
            passed.incrementAndGet();
          }
        };
    Thread others =
        new Thread(
            () -> {
              call.run();
              call.run();
            });

    interrupted.inBetween = others;
    call.run();
    others.join();

    assertThat(passed).as("three calls with a limit of two").hasValue(2);
    assertThat(limiter.tryAcquire("erin")).as("the window was not started again").isEqualTo(60);
  }

  @Test
  void theNumberOfKeptSubjectsIsBoundedAndASubjectOfAnySizeCostsTheSame() {
    CallRateLimiter limiter = new CallRateLimiter(5, clock, 50);
    for (int i = 0; i < 5_000; i++) {
      assertThat(limiter.tryAcquire("subject-" + i)).isZero();
    }
    assertThat(limiter.trackedSubjects()).hasSizeLessThanOrEqualTo(50);

    String huge = "s".repeat(200_000);
    assertThat(limiter.tryAcquire(huge)).isZero();
    assertThat(limiter.trackedSubjects())
        .hasSizeLessThanOrEqualTo(50)
        .allMatch(key -> key.matches("[0-9a-f]{64}"));
  }

  @Test
  void aThousandCallersAreCountedAtTheSameTimeUntilTheirWindowsEnd() {
    CallRateLimiter limiter = new CallRateLimiter(1, clock);
    for (int i = 0; i < 1_000; i++) {
      assertThat(limiter.tryAcquire("caller-" + i)).isZero();
    }
    clock.advanceMillis(59_000);
    for (int i = 0; i < 1_000; i++) {
      assertThat(limiter.tryAcquire("caller-" + i)).as("caller %s", i).isEqualTo(1);
    }
    clock.advanceMillis(120_000);
    assertThat(limiter.trackedSubjects()).as("nothing stays for ever").isEmpty();
  }

  @Test
  void aLimitBelowOneIsRefused() {
    assertThatThrownBy(() -> new CallRateLimiter(0, clock))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
