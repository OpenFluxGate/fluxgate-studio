package org.fluxgate.studio.mcp.ops;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;

/**
 * Limits the tool calls of one subject to a number per minute. The window is fixed, starts with the
 * first counted call of the subject and lasts one minute. Everything is kept in the memory of this
 * instance and nothing is shared between instances. Memory is bounded, because a subject is kept as
 * a fingerprint of fixed size and the number of kept subjects has an upper limit. Should more
 * subjects than that be active within a minute, the ones that were idle longest start a new window.
 */
public final class CallRateLimiter {

  static final long WINDOW_MILLIS = 60_000;
  static final int DEFAULT_MAX_SUBJECTS = 10_000;

  private final int callsPerMinute;
  private final Clock clock;
  private final Cache<String, Window> windows;

  private record Window(long startMillis, int calls) {}

  public CallRateLimiter(int callsPerMinute, Clock clock) {
    this(callsPerMinute, clock, DEFAULT_MAX_SUBJECTS);
  }

  CallRateLimiter(int callsPerMinute, Clock clock, int maxSubjects) {
    if (callsPerMinute < 1) {
      throw new IllegalArgumentException("The number of calls per minute must be 1 or more");
    }
    this.callsPerMinute = callsPerMinute;
    this.clock = clock;
    this.windows =
        Caffeine.newBuilder()
            .maximumSize(maxSubjects)
            .ticker(() -> clock.millis() * 1_000_000)
            .expireAfterWrite(Duration.ofMillis(2 * WINDOW_MILLIS))
            .executor(Runnable::run)
            .build();
  }

  /**
   * Counts one call of the subject. Zero means the call may run. Any other value means the call is
   * refused and tells how many seconds are left until the window of the subject ends.
   */
  public int tryAcquire(String subject) {
    int[] retryAfterSeconds = new int[1];
    windows
        .asMap()
        .compute(
            fingerprint(subject),
            (key, window) -> {
              // Read in here, because an earlier look can be older than the window by now.
              long now = clock.millis();
              boolean current =
                  window != null
                      && now >= window.startMillis()
                      && now - window.startMillis() < WINDOW_MILLIS;
              if (!current) {
                return new Window(now, 1);
              }
              if (window.calls() < callsPerMinute) {
                return new Window(window.startMillis(), window.calls() + 1);
              }
              long leftMillis = window.startMillis() + WINDOW_MILLIS - now;
              retryAfterSeconds[0] = (int) Math.max(1, (leftMillis + 999) / 1000);
              return window;
            });
    return retryAfterSeconds[0];
  }

  /** The fingerprints of the subjects that are kept at the moment, after pending evictions ran. */
  Set<String> trackedSubjects() {
    windows.cleanUp();
    return Set.copyOf(windows.asMap().keySet());
  }

  private static String fingerprint(String subject) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(subject.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA 256 is missing", e);
    }
  }
}
