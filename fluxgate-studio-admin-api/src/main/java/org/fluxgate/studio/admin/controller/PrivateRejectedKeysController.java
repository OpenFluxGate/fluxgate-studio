package org.fluxgate.studio.admin.controller;

import java.time.Clock;
import java.util.List;
import org.fluxgate.studio.admin.monitoring.KeyMasker;
import org.fluxgate.studio.admin.monitoring.LivePrivacy;
import org.fluxgate.studio.admin.monitoring.LiveRollupProperties;
import org.fluxgate.studio.admin.monitoring.MonitoringRange;
import org.fluxgate.studio.admin.monitoring.MonitoringService;
import org.fluxgate.studio.admin.settings.MenuPolicy;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/monitoring")
@MenuAccess(MenuPolicy.OVERVIEW)
public class PrivateRejectedKeysController {
  private final MonitoringService service;
  private final Clock clock;
  private final LivePrivacy privacy;

  public PrivateRejectedKeysController(
      MonitoringService service, Clock clock, LiveRollupProperties properties) {
    this.service = service;
    this.clock = clock;
    this.privacy = properties.enabled() ? new LivePrivacy(properties.fingerprintSecret()) : null;
  }

  @GetMapping("/top-rejected-private")
  @PreAuthorize(Roles.READER)
  public List<PrivateRejectedKey> rejected(
      @RequestParam(required = false) String window,
      @RequestParam(required = false) Long from,
      @RequestParam(required = false) Long to,
      @RequestParam(required = false) String ruleSetId,
      @RequestParam(defaultValue = "20") int limit) {
    if (privacy == null) return List.of();
    MonitoringRange range = MonitoringRange.of(window, from, to, clock.millis());
    String set = ruleSetId == null || ruleSetId.isBlank() ? null : ruleSetId;
    return service.topRejected(range, set, limit, true).stream()
        .filter(row -> row.key() != null && !row.key().isBlank())
        .map(
            row ->
                new PrivateRejectedKey(
                    row.ruleSetId(),
                    KeyMasker.mask(row.key()),
                    privacy.rejectedFingerprint(row.ruleSetId(), row.key()),
                    true,
                    row.rejected(),
                    row.lastRejectedAt()))
        .toList();
  }

  public record PrivateRejectedKey(
      String ruleSetId, String key, String k, boolean masked, long rejected, long lastRejectedAt) {}
}
