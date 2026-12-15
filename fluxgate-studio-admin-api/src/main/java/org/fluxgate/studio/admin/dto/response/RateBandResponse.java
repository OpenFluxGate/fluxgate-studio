package org.fluxgate.studio.admin.dto.response;

/**
 * Response DTO for rate limit band. The quota period is read only. It is set only for calendar
 * quota bands, and this editor keeps their fixed window algorithm.
 */
public record RateBandResponse(
    long windowSeconds, long capacity, String label, String algorithm, String quotaPeriod) {

  /** Band without algorithm details. */
  public RateBandResponse(long windowSeconds, long capacity, String label) {
    this(windowSeconds, capacity, label, null, null);
  }
}
