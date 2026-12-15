package org.fluxgate.studio.admin.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.fluxgate.core.config.RateLimitAlgorithm;
import org.fluxgate.studio.admin.validation.EnumValue;

/**
 * Request DTO for rate limit band configuration. The algorithm is optional. When it is omitted, a
 * band that matches a stored band keeps the stored algorithm and a new band uses the token bucket.
 */
public record RateBandRequest(
    @NotNull(message = "windowSeconds is required")
        @Min(value = 1, message = "windowSeconds must be at least 1")
        Long windowSeconds,
    @NotNull(message = "capacity is required")
        @Min(value = 1, message = "capacity must be at least 1")
        Long capacity,
    String label,
    @EnumValue(enumClass = RateLimitAlgorithm.class) String algorithm) {

  /** Band without an algorithm, as sent by clients that predate the algorithm field. */
  public RateBandRequest(Long windowSeconds, Long capacity, String label) {
    this(windowSeconds, capacity, label, null);
  }
}
