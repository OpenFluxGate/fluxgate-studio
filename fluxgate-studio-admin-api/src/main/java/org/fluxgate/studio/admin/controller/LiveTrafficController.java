package org.fluxgate.studio.admin.controller;

import org.fluxgate.studio.admin.monitoring.LiveTrafficResponse;
import org.fluxgate.studio.admin.monitoring.LiveTrafficService;
import org.fluxgate.studio.admin.settings.MenuPolicy;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/monitoring")
@MenuAccess(MenuPolicy.OVERVIEW)
public class LiveTrafficController {
  private final LiveTrafficService service;

  public LiveTrafficController(LiveTrafficService service) {
    this.service = service;
  }

  @GetMapping("/live")
  @PreAuthorize(Roles.READER)
  public LiveTrafficResponse live() {
    return service.live();
  }
}
