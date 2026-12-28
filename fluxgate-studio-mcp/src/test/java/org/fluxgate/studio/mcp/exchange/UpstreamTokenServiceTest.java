package org.fluxgate.studio.mcp.exchange;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.fluxgate.studio.mcp.context.UpstreamAccess;
import org.fluxgate.studio.mcp.exchange.ExchangeOutcome.Kind;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StubIssuer.Mode;
import org.fluxgate.studio.mcp.support.StubIssuer.Script;
import org.junit.jupiter.api.Test;

/**
 * The rules for keeping an exchanged token, with a clock that the test moves. The stub issuer
 * answers over real HTTP, and the number of exchanges it recorded shows whether a kept token was
 * used.
 */
class UpstreamTokenServiceTest {

  private static final Duration ONE_MINUTE = Duration.ofSeconds(60);

  private static String tokenOf(ExchangeOutcome outcome) {
    return ((UpstreamAccess.Granted) outcome.access()).token();
  }

  @Test
  void aKeptTokenIsUsedUntilTheConfiguredBoundAndNotLonger() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-bound";
      String token = fixture.issuer.mint(subject);
      ExchangeOutcome first = fixture.obtain(token, subject, 300);
      assertThat(first.kind()).isEqualTo(Kind.OK);
      assertThat(fixture.service.keptKeys()).containsExactly(StubIssuer.sha256(token));

      fixture.clock.advance(Duration.ofSeconds(59));
      assertThat(fixture.obtain(token, subject, 240)).isSameAs(first);
      assertThat(fixture.exchanges(subject)).isEqualTo(1);

      fixture.clock.advance(Duration.ofSeconds(2));
      ExchangeOutcome later = fixture.obtain(token, subject, 240);
      assertThat(later.kind()).isEqualTo(Kind.OK);
      assertThat(later).isNotSameAs(first);
      assertThat(tokenOf(later).equals(tokenOf(first))).isFalse();
      assertThat(fixture.exchanges(subject)).isEqualTo(2);
    }
  }

  @Test
  void aKeptTokenIsNotUsedInTheLastSecondsOfTheTokenOfTheCaller() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-caller-expiry";
      String token = fixture.issuer.mint(subject);
      Instant expiry = fixture.clock.instant().plusSeconds(20);
      ExchangeOutcome first = fixture.service.obtain(token, subject, expiry);
      assertThat(first.kind()).isEqualTo(Kind.OK);

      fixture.clock.advance(Duration.ofSeconds(14));
      assertThat(fixture.service.obtain(token, subject, expiry)).isSameAs(first);
      assertThat(fixture.exchanges(subject)).isEqualTo(1);

      fixture.clock.advance(Duration.ofSeconds(2));
      assertThat(fixture.service.obtain(token, subject, expiry)).isNotSameAs(first);
      assertThat(fixture.exchanges(subject)).isEqualTo(2);
    }
  }

  @Test
  void aKeptTokenIsNotUsedInTheLastSecondsOfTheExchangedToken() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-upstream-expiry";
      fixture.issuer.script(subject, Script.user().withLifetime(12));
      String token = fixture.issuer.mint(subject);
      Instant expiry = fixture.clock.instant().plusSeconds(300);
      ExchangeOutcome first = fixture.service.obtain(token, subject, expiry);
      assertThat(first.kind()).isEqualTo(Kind.OK);

      fixture.clock.advance(Duration.ofSeconds(5));
      assertThat(fixture.service.obtain(token, subject, expiry)).isSameAs(first);
      assertThat(fixture.exchanges(subject)).isEqualTo(1);

      fixture.clock.advance(Duration.ofSeconds(3));
      assertThat(fixture.service.obtain(token, subject, expiry)).isNotSameAs(first);
      assertThat(fixture.exchanges(subject)).isEqualTo(2);
    }
  }

  @Test
  void aTokenThatExpiresWithinTheMarginIsHandedOutButNotKept() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-margin";
      String token = fixture.issuer.mint(subject);
      Instant expiry = fixture.clock.instant().plusSeconds(4);
      assertThat(fixture.service.obtain(token, subject, expiry).kind()).isEqualTo(Kind.OK);
      assertThat(fixture.service.keptKeys()).isEmpty();
      assertThat(fixture.service.obtain(token, subject, expiry).kind()).isEqualTo(Kind.OK);
      assertThat(fixture.exchanges(subject)).isEqualTo(2);
      assertThat(fixture.service.obtain(token, subject, null).kind()).isEqualTo(Kind.OK);
      assertThat(fixture.service.keptKeys()).isEmpty();
    }
  }

  @Test
  void aRejectionIsRememberedForThirtySeconds() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-rejected";
      fixture.issuer.script(subject, Script.of(Mode.INVALID_TOKEN));
      String token = fixture.issuer.mint(subject);
      Instant expiry = fixture.clock.instant().plusSeconds(300);
      ExchangeOutcome first = fixture.service.obtain(token, subject, expiry);
      assertThat(first.kind()).isEqualTo(Kind.SUBJECT_REJECTED);
      assertThat(first.access()).isNull();
      assertThat(fixture.service.keptKeys()).isEmpty();

      fixture.clock.advance(Duration.ofSeconds(29));
      assertThat(fixture.service.obtain(token, subject, expiry).kind())
          .isEqualTo(Kind.SUBJECT_REJECTED);
      assertThat(fixture.exchanges(subject)).isEqualTo(1);

      fixture.clock.advance(Duration.ofSeconds(2));
      fixture.issuer.script(subject, Script.user());
      assertThat(fixture.service.obtain(token, subject, expiry).kind()).isEqualTo(Kind.OK);
      assertThat(fixture.exchanges(subject)).isEqualTo(2);
    }
  }

  @Test
  void aRejectionIsNotRememberedBeyondTheExpiryOfTheTokenPlusTheSkew() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-rejected-short";
      fixture.issuer.script(subject, Script.of(Mode.INVALID_GRANT));
      String token = fixture.issuer.mint(subject);
      Instant expiry = fixture.clock.instant().plusSeconds(5);
      assertThat(fixture.service.obtain(token, subject, expiry).kind())
          .isEqualTo(Kind.SUBJECT_REJECTED);

      fixture.clock.advance(Duration.ofSeconds(14));
      fixture.service.obtain(token, subject, expiry);
      assertThat(fixture.exchanges(subject)).isEqualTo(1);

      fixture.clock.advance(Duration.ofSeconds(2));
      fixture.service.obtain(token, subject, expiry);
      assertThat(fixture.exchanges(subject)).isEqualTo(2);
    }
  }

  @Test
  void aRejectionOfATokenThatExpiredLongAgoIsNotRememberedAtAll() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-rejected-old";
      fixture.issuer.script(subject, Script.of(Mode.INVALID_TOKEN));
      String token = fixture.issuer.mint(subject);
      Instant expiry = fixture.clock.instant().minusSeconds(60);
      fixture.service.obtain(token, subject, expiry);
      fixture.service.obtain(token, subject, expiry);
      fixture.service.obtain(token, subject, null);
      assertThat(fixture.exchanges(subject)).isEqualTo(3);
    }
  }

  @Test
  void aBoundOfZeroKeepsNoTokenAndNoRejection() {
    try (ExchangeFixture fixture = new ExchangeFixture(Duration.ZERO)) {
      String subject = "svc-zero";
      String token = fixture.issuer.mint(subject);
      assertThat(fixture.obtain(token, subject, 300).kind()).isEqualTo(Kind.OK);
      assertThat(fixture.obtain(token, subject, 300).kind()).isEqualTo(Kind.OK);
      assertThat(fixture.exchanges(subject)).isEqualTo(2);
      assertThat(fixture.service.keptKeys()).isEmpty();

      String rejectedSubject = "svc-zero-rejected";
      fixture.issuer.script(rejectedSubject, Script.of(Mode.INVALID_TOKEN));
      String rejected = fixture.issuer.mint(rejectedSubject);
      fixture.obtain(rejected, rejectedSubject, 300);
      fixture.obtain(rejected, rejectedSubject, 300);
      assertThat(fixture.exchanges(rejectedSubject)).isEqualTo(2);
    }
  }

  @Test
  void theNumberOfKeptTokensIsBounded() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE, 3, List.of("user"))) {
      String subject = "svc-size";
      for (int i = 0; i < 9; i++) {
        assertThat(fixture.obtain(fixture.issuer.mint(subject), subject, 300).kind())
            .isEqualTo(Kind.OK);
      }
      assertThat(fixture.service.keptKeys()).hasSizeBetween(1, 3);

      String rejected = "svc-size-rejected";
      fixture.issuer.script(rejected, Script.of(Mode.INVALID_TOKEN));
      for (int i = 0; i < 9; i++) {
        assertThat(fixture.obtain(fixture.issuer.mint(rejected), rejected, 300).kind())
            .isEqualTo(Kind.SUBJECT_REJECTED);
      }
      assertThat(fixture.service.rejectedKeys()).hasSizeBetween(1, 3);
    }
  }

  @Test
  void aFailureIsNotRemembered() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-failure";
      String token = fixture.issuer.mint(subject);
      fixture.issuer.script(subject, Script.of(Mode.SERVER_ERROR));
      ExchangeOutcome unavailable = fixture.obtain(token, subject, 300);
      assertThat(unavailable.kind()).isEqualTo(Kind.UNAVAILABLE);
      assertThat(unavailable.access())
          .isEqualTo(UpstreamAccess.failed(UpstreamAccess.FailureKind.UNAVAILABLE));

      fixture.issuer.script(subject, Script.user().withRoles("admin"));
      ExchangeOutcome misconfigured = fixture.obtain(token, subject, 300);
      assertThat(misconfigured.kind()).isEqualTo(Kind.MISCONFIGURED);
      assertThat(misconfigured.access())
          .isEqualTo(UpstreamAccess.failed(UpstreamAccess.FailureKind.MISCONFIGURED));
      assertThat(fixture.service.keptKeys()).isEmpty();

      fixture.issuer.script(subject, Script.user());
      assertThat(fixture.obtain(token, subject, 300).kind()).isEqualTo(Kind.OK);
      assertThat(fixture.exchanges(subject)).isEqualTo(3);
    }
  }

  @Test
  void anExchangedTokenForAnotherSubjectIsNeverUsed() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-subject";
      String token = fixture.issuer.mint(subject);
      assertThat(fixture.obtain(token, "somebody-else", 300).kind()).isEqualTo(Kind.MISCONFIGURED);
      assertThat(fixture.obtain(token, null, 300).kind()).isEqualTo(Kind.MISCONFIGURED);
      assertThat(fixture.service.keptKeys()).isEmpty();
    }
  }

  @Test
  void keysThatCannotBeFetchedMakeTheExchangeUnavailable() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-keys";
      String token = fixture.issuer.mint(subject);
      fixture.issuer.keySetFailing(true);
      try {
        assertThat(fixture.obtain(token, subject, 300).kind()).isEqualTo(Kind.UNAVAILABLE);
      } finally {
        fixture.issuer.keySetFailing(false);
      }
      fixture.clock.advance(Duration.ofSeconds(5));
      assertThat(fixture.obtain(token, subject, 300).kind()).isEqualTo(Kind.OK);
    }
  }

  @Test
  void callersThatArriveTogetherShareOneExchange() throws Exception {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-single-flight";
      fixture.issuer.script(subject, Script.user().withDelay(Duration.ofMillis(400)));
      String token = fixture.issuer.mint(subject);
      int callers = 16;
      ExecutorService pool = Executors.newFixedThreadPool(callers);
      try {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ExchangeOutcome>> pending = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
          Callable<ExchangeOutcome> call =
              () -> {
                start.await();
                return fixture.obtain(token, subject, 300);
              };
          pending.add(pool.submit(call));
        }
        start.countDown();
        Set<ExchangeOutcome> outcomes = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Future<ExchangeOutcome> future : pending) {
          outcomes.add(future.get(30, TimeUnit.SECONDS));
        }
        assertThat(outcomes).hasSize(1);
        assertThat(outcomes.iterator().next().kind()).isEqualTo(Kind.OK);
        assertThat(fixture.exchanges(subject)).isEqualTo(1);
      } finally {
        pool.shutdownNow();
      }
    }
  }

  @Test
  void callersThatArriveTogetherWithoutACacheStillShareTheRunningExchange() throws Exception {
    try (ExchangeFixture fixture = new ExchangeFixture(Duration.ZERO)) {
      String subject = "svc-single-flight-no-cache";
      fixture.issuer.script(subject, Script.user().withDelay(Duration.ofMillis(600)));
      String token = fixture.issuer.mint(subject);
      int callers = 8;
      ExecutorService pool = Executors.newFixedThreadPool(callers);
      try {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ExchangeOutcome>> pending = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
          Callable<ExchangeOutcome> call =
              () -> {
                start.await();
                return fixture.obtain(token, subject, 300);
              };
          pending.add(pool.submit(call));
        }
        start.countDown();
        for (Future<ExchangeOutcome> future : pending) {
          assertThat(future.get(30, TimeUnit.SECONDS).kind()).isEqualTo(Kind.OK);
        }
        assertThat(fixture.exchanges(subject)).isLessThan(callers);
      } finally {
        pool.shutdownNow();
      }
    }
  }

  @Test
  void noStringFormOfAnOutcomeHoldsTheToken() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "svc-text";
      ExchangeOutcome outcome = fixture.obtain(fixture.issuer.mint(subject), subject, 300);
      assertThat(outcome.toString().contains(tokenOf(outcome))).isFalse();
      assertThat(outcome.toString())
          .isEqualTo("ExchangeOutcome[kind=OK, access=UpstreamAccess[granted]]");
    }
  }

  @Test
  void theTokenOfTheCallerIsKeptAsItsSha256AlsoAfterARejection() {
    assertThat(UpstreamTokenService.sha256("abc"))
        .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String token = fixture.issuer.mint("svc-key");
      assertThat(fixture.obtain(token, "svc-key", 300).kind()).isEqualTo(Kind.OK);
      fixture.issuer.script("svc-key-rejected", Script.of(Mode.INVALID_TOKEN));
      String rejected = fixture.issuer.mint("svc-key-rejected");
      assertThat(fixture.obtain(rejected, "svc-key-rejected", 300).kind())
          .isEqualTo(Kind.SUBJECT_REJECTED);

      assertThat(fixture.service.keptKeys()).containsExactly(StubIssuer.sha256(token));
      assertThat(fixture.service.rejectedKeys()).containsExactly(StubIssuer.sha256(rejected));
    }
  }

  @Test
  void theCachesForgetNothingBeforeTheConfiguredTimeAndEverythingAfterIt() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      fixture.obtain(fixture.issuer.mint("svc-memory"), "svc-memory", 300);
      fixture.issuer.script("svc-memory-rejected", Script.of(Mode.INVALID_TOKEN));
      fixture.obtain(fixture.issuer.mint("svc-memory-rejected"), "svc-memory-rejected", 300);

      fixture.clock.advance(Duration.ofSeconds(29));
      assertThat(fixture.service.keptKeys()).hasSize(1);
      assertThat(fixture.service.rejectedKeys()).hasSize(1);
      fixture.clock.advance(Duration.ofSeconds(2));
      assertThat(fixture.service.rejectedKeys()).isEmpty();
      fixture.clock.advance(Duration.ofSeconds(28));
      assertThat(fixture.service.keptKeys()).hasSize(1);
      fixture.clock.advance(Duration.ofSeconds(2));
      assertThat(fixture.service.keptKeys()).isEmpty();
    }
  }
}
