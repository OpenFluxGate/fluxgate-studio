package org.fluxgate.studio.admin.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;

/**
 * Response DTO for rate limit rule.
 *
 * <p>{@code version} is the optimistic locking token. It must be echoed back on {@code PUT} either
 * in the request body or through the {@code If-Match} header.
 */
public record RuleResponse(
    String id,
    String name,
    boolean enabled,
    String scope,
    String keyStrategyId,
    String onLimitExceedPolicy,
    List<RateBandResponse> bands,
    String ruleSetId,
    List<String> tags,
    Map<String, Object> attributes,
    long version,
    @Schema(
            description =
                "Why services refuse every request of the rule set as long as the rule is stored as"
                    + " it is. Left out when they do not. UNNAMED_LIMITS: several limits share one"
                    + " placeholder name. TOKEN_BUCKET_TOO_LARGE: services with Redis cannot count a"
                    + " token bucket of the rule.")
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        List<RuleProblem> problems) {

  /** Rule that services can load. */
  public RuleResponse(
      String id,
      String name,
      boolean enabled,
      String scope,
      String keyStrategyId,
      String onLimitExceedPolicy,
      List<RateBandResponse> bands,
      String ruleSetId,
      List<String> tags,
      Map<String, Object> attributes,
      long version) {
    this(
        id,
        name,
        enabled,
        scope,
        keyStrategyId,
        onLimitExceedPolicy,
        bands,
        ruleSetId,
        tags,
        attributes,
        version,
        List.of());
  }
}
