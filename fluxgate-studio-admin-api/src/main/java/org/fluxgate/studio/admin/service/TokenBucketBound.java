package org.fluxgate.studio.admin.service;

import org.fluxgate.core.config.RateLimitAlgorithm;
import org.fluxgate.core.config.RateLimitBand;

/**
 * The largest token bucket that services with Redis can count. The script in Redis multiplies the
 * capacity by the window in microseconds, and the product may not pass two to the power of 53. With
 * a larger one a service refuses every request of the rule set. Sliding and fixed windows have no
 * such bound, and neither have services that count without Redis.
 */
final class TokenBucketBound {

  /** Two to the power of 53 microseconds, in whole seconds. */
  private static final long CAPACITY_TIMES_SECONDS = 9_007_199_254L;

  /** By default Redis forgets a sliding window that saw no request for seven days. */
  private static final long SLIDING_WINDOW_SECONDS = 604_800L;

  private TokenBucketBound() {}

  static boolean exceededBy(RateLimitBand band) {
    return band.getAlgorithm() == RateLimitAlgorithm.TOKEN_BUCKET
        && band.getCapacity() > largestCapacity(band);
  }

  /** Says what fits, in words that the API can return. */
  static String describe(RateLimitBand band) {
    long seconds = band.getWindow().toSeconds();
    return "in services that use Redis a token bucket holds at most "
        + largestCapacity(band)
        + " requests per "
        + seconds
        + " seconds; use "
        + (seconds > SLIDING_WINDOW_SECONDS ? "FIXED_WINDOW" : "SLIDING_WINDOW or FIXED_WINDOW")
        + " for a larger limit";
  }

  private static long largestCapacity(RateLimitBand band) {
    return CAPACITY_TIMES_SECONDS / Math.max(1, band.getWindow().toSeconds());
  }
}
