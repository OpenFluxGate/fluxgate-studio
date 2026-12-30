package org.fluxgate.studio.admin.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.fluxgate.studio.admin.dto.response.RuleSetStatusResponse;
import org.fluxgate.studio.admin.exception.InvalidRuleException;
import org.fluxgate.studio.admin.service.PolicyPublicationService;
import org.fluxgate.studio.admin.service.RuleService;
import org.fluxgate.studio.admin.settings.MenuPolicy;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tells the console what to warn about before a rule is saved. The path stands apart from the ones
 * that publish a policy, so that the console can open this one without opening those.
 */
@RestController
@Tag(name = "Rules", description = "Rate limit rule management APIs")
@MenuAccess(MenuPolicy.RULES)
public class RuleSetStatusController {

  private final RuleService ruleService;
  private final PolicyPublicationService policies;

  public RuleSetStatusController(RuleService ruleService, PolicyPublicationService policies) {
    this.ruleService = ruleService;
    this.policies = policies;
  }

  @GetMapping("/api/rule-set-status")
  @PreAuthorize("hasAnyRole('USER', 'ADMIN')")
  @Operation(
      summary = "Get rule set status",
      description =
          "Whether the rule set has a published policy, and how many keys its deny list holds. The"
              + " keys themselves are never returned.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Status retrieved successfully"),
    @ApiResponse(responseCode = "400", description = "Rule set ID missing"),
    @ApiResponse(responseCode = "503", description = "Policy storage not available")
  })
  public RuleSetStatusResponse status(
      @Parameter(description = "ID of the rule set", required = true)
          @RequestParam(required = false)
          String ruleSetId) {
    if (ruleSetId == null || ruleSetId.isBlank()) {
      throw new InvalidRuleException("ruleSetId", "must not be empty");
    }
    return new RuleSetStatusResponse(
        policies.isPublished(ruleSetId), ruleService.countDeniedKeys(ruleSetId));
  }
}
