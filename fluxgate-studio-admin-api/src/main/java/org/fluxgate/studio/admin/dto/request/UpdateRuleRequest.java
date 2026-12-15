package org.fluxgate.studio.admin.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import java.util.Map;
import org.fluxgate.core.config.LimitScope;
import org.fluxgate.core.config.OnLimitExceedPolicy;
import org.fluxgate.studio.admin.validation.EnumValue;

/**
 * Request DTO for updating an existing rate limit rule.
 *
 * <p>{@link #version()} carries the optimistic locking token returned by the previous read. It may
 * be omitted when the {@code If-Match} request header is used instead.
 *
 * <p>This editor changes only the fields declared here. MongoDB matcher, priority, access-control,
 * calendar quota and unknown extension fields are preserved. The algorithm of each band is
 * editable. A band sent without an algorithm keeps the algorithm of the stored band with the same
 * label, or with the same window when neither has a label. A rename or an unlabelled window change
 * that would drop a stored sliding window or fixed window band is rejected unless it sends the
 * algorithm. Keep the label of each extended band stable. Ambiguous renames or removals, a rename
 * or removal of a calendar quota band, calendar duration changes and a calendar quota band moved
 * off the fixed window require an extended editor and are rejected rather than silently discarding
 * policy metadata. Attributes are merged with stored attributes so omitted extension values survive
 * an edit.
 */
public record UpdateRuleRequest(
    @NotBlank(message = "name is required") String name,
    boolean enabled,
    @NotBlank(message = "scope is required") @EnumValue(enumClass = LimitScope.class) String scope,
    @NotBlank(message = "keyStrategyId is required") String keyStrategyId,
    @NotBlank(message = "onLimitExceedPolicy is required")
        @EnumValue(enumClass = OnLimitExceedPolicy.class)
        String onLimitExceedPolicy,
    @NotEmpty(message = "bands must not be empty") @Valid List<RateBandRequest> bands,
    String ruleSetId,
    List<String> tags,
    Map<String, Object> attributes,
    @Min(value = 0, message = "version must not be negative") Long version) {}
