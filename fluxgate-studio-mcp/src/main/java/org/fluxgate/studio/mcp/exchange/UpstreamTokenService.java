package org.fluxgate.studio.mcp.exchange;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gives every authenticated request its upstream token. An exchanged token is kept under the SHA
 * 256 of the token it was exchanged for, never longer than either token lives and never longer than
 * the configured bound. Requests that arrive with the same token while an exchange is running wait
 * for that one exchange. A token that the authorization server rejected is remembered for a short
 * time. The token of the caller is used for the exchange and not kept.
 */
public final class UpstreamTokenService {

  /** Taken off the earlier expiry, so that a kept token is never handed out at its last moment. */
  static final Duration EXPIRY_MARGIN = Duration.ofSeconds(5);

  /** Longest time a rejected subject token is remembered. */
  static final Duration REJECTION_MEMORY = Duration.ofSeconds(30);

  static final int DEFAULT_MAX_ENTRIES = 10_000;

  private static final Logger log = LoggerFactory.getLogger(UpstreamTokenService.class);

  private record Kept(ExchangeOutcome outcome, Instant usableUntil) {}

  private final TokenExchangeClient client;
  private final UpstreamTokenVerifier verifier;
  private final Duration cacheMax;
  private final Duration clockSkew;
  private final Clock clock;
  private final boolean cacheEnabled;
  private final Cache<String, Kept> granted;
  private final Cache<String, Instant> rejected;
  private final ConcurrentHashMap<String, CompletableFuture<ExchangeOutcome>> running =
      new ConcurrentHashMap<>();

  public UpstreamTokenService(
      TokenExchangeClient client,
      UpstreamTokenVerifier verifier,
      Duration cacheMax,
      Duration clockSkew,
      Clock clock) {
    this(client, verifier, cacheMax, clockSkew, clock, DEFAULT_MAX_ENTRIES);
  }

  UpstreamTokenService(
      TokenExchangeClient client,
      UpstreamTokenVerifier verifier,
      Duration cacheMax,
      Duration clockSkew,
      Clock clock,
      int maxEntries) {
    this.client = client;
    this.verifier = verifier;
    this.cacheMax = cacheMax;
    this.clockSkew = clockSkew;
    this.clock = clock;
    this.cacheEnabled = !cacheMax.isZero();
    Duration kept = cacheEnabled ? cacheMax : Duration.ofSeconds(1);
    this.granted =
        Caffeine.newBuilder()
            .maximumSize(maxEntries)
            .ticker(() -> clock.millis() * 1_000_000)
            .expireAfterWrite(kept)
            .executor(Runnable::run)
            .build();
    this.rejected =
        Caffeine.newBuilder()
            .maximumSize(maxEntries)
            .ticker(() -> clock.millis() * 1_000_000)
            .expireAfterWrite(REJECTION_MEMORY)
            .executor(Runnable::run)
            .build();
  }

  /**
   * Returns the upstream access for the given subject token. It never throws and never returns
   * null. The subject token is validated by the caller of this method.
   */
  public ExchangeOutcome obtain(String subjectToken, String subject, Instant subjectExpiry) {
    String key = sha256(subjectToken);
    ExchangeOutcome known = remembered(key);
    if (known != null) {
      return known;
    }
    CompletableFuture<ExchangeOutcome> mine = new CompletableFuture<>();
    CompletableFuture<ExchangeOutcome> other = running.putIfAbsent(key, mine);
    if (other != null) {
      return other.join();
    }
    try {
      ExchangeOutcome again = remembered(key);
      ExchangeOutcome outcome =
          again != null ? again : exchange(key, subjectToken, subject, subjectExpiry);
      mine.complete(outcome);
      return outcome;
    } finally {
      mine.complete(ExchangeOutcome.misconfigured());
      running.remove(key, mine);
    }
  }

  /** The keys of the exchanged tokens that are kept right now. */
  Set<String> keptKeys() {
    granted.cleanUp();
    return Set.copyOf(granted.asMap().keySet());
  }

  /** The keys of the rejected subject tokens that are remembered right now. */
  Set<String> rejectedKeys() {
    rejected.cleanUp();
    return Set.copyOf(rejected.asMap().keySet());
  }

  private ExchangeOutcome remembered(String key) {
    if (!cacheEnabled) {
      return null;
    }
    Instant now = clock.instant();
    Kept kept = granted.getIfPresent(key);
    if (kept != null) {
      if (now.isBefore(kept.usableUntil())) {
        return kept.outcome();
      }
      granted.invalidate(key);
    }
    Instant rejectedUntil = rejected.getIfPresent(key);
    if (rejectedUntil != null) {
      if (now.isBefore(rejectedUntil)) {
        return ExchangeOutcome.subjectRejected();
      }
      rejected.invalidate(key);
    }
    return null;
  }

  private ExchangeOutcome exchange(
      String key, String subjectToken, String subject, Instant subjectExpiry) {
    TokenExchangeClient.Answer answer;
    try {
      answer = client.exchange(subjectToken);
    } catch (RuntimeException e) {
      return misconfigured("the token exchange failed unexpectedly, " + e.getClass().getName());
    }
    if (answer instanceof TokenExchangeClient.Answer.SubjectRejected) {
      rememberRejection(key, subjectExpiry);
      log.debug("The authorization server rejected the subject token of a caller");
      return ExchangeOutcome.subjectRejected();
    }
    if (answer instanceof TokenExchangeClient.Answer.Unavailable unavailable) {
      return unavailable(unavailable.reason());
    }
    if (answer instanceof TokenExchangeClient.Answer.Misconfigured misconfigured) {
      return misconfigured(misconfigured.reason());
    }
    String token = ((TokenExchangeClient.Answer.Issued) answer).accessToken();
    UpstreamTokenVerifier.Verdict verdict;
    try {
      verdict = verifier.verify(token, subject);
    } catch (RuntimeException e) {
      return misconfigured("the exchanged token could not be verified, " + e.getClass().getName());
    }
    if (verdict instanceof UpstreamTokenVerifier.Verdict.KeysUnavailable) {
      return unavailable("the signing keys could not be fetched");
    }
    if (verdict instanceof UpstreamTokenVerifier.Verdict.Refused refused) {
      return misconfigured(refused.reason());
    }
    Instant tokenExpiry = ((UpstreamTokenVerifier.Verdict.Accepted) verdict).expiresAt();
    ExchangeOutcome outcome = ExchangeOutcome.ok(token);
    keep(key, outcome, subjectExpiry, tokenExpiry);
    return outcome;
  }

  private void keep(
      String key, ExchangeOutcome outcome, Instant subjectExpiry, Instant tokenExpiry) {
    if (!cacheEnabled || subjectExpiry == null || tokenExpiry == null) {
      return;
    }
    Instant now = clock.instant();
    Instant earlier = tokenExpiry.isBefore(subjectExpiry) ? tokenExpiry : subjectExpiry;
    Instant usableUntil = earlier.minus(EXPIRY_MARGIN);
    Instant bound = now.plus(cacheMax);
    if (bound.isBefore(usableUntil)) {
      usableUntil = bound;
    }
    if (usableUntil.isAfter(now)) {
      granted.put(key, new Kept(outcome, usableUntil));
    }
  }

  private void rememberRejection(String key, Instant subjectExpiry) {
    if (!cacheEnabled || subjectExpiry == null) {
      return;
    }
    Instant now = clock.instant();
    Instant until = now.plus(REJECTION_MEMORY);
    Instant bound = subjectExpiry.plus(clockSkew);
    if (bound.isBefore(until)) {
      until = bound;
    }
    if (until.isAfter(now)) {
      rejected.put(key, until);
    }
  }

  private static ExchangeOutcome unavailable(String reason) {
    log.warn("Token exchange is not available, {}", reason);
    return ExchangeOutcome.unavailable();
  }

  private static ExchangeOutcome misconfigured(String reason) {
    log.error("Token exchange is not set up correctly, {}", reason);
    return ExchangeOutcome.misconfigured();
  }

  static String sha256(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA 256 is not available", e);
    }
  }
}
