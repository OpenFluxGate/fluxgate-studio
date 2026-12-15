package org.fluxgate.studio.admin.dto.response;

/**
 * Per band outcome of a rate limit dry run. The algorithm is the configured algorithm of the band.
 * The numbers are always computed as a token bucket, so they only approximate sliding and fixed
 * window bands.
 */
public record BandSimulationResponse(
    String label,
    long windowSeconds,
    long capacity,
    String algorithm,
    long available,
    long consumed,
    long remaining,
    boolean exceeded) {}
