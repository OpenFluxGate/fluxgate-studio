package org.fluxgate.studio.admin.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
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
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<RuleProblem> problems) {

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
