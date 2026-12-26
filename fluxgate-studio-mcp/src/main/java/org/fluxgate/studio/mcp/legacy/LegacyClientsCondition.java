package org.fluxgate.studio.mcp.legacy;

import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Tells whether clients of older protocol revisions are served. The switch is read with the binder
 * that also fills the properties of this application, so every spelling of true and false that the
 * properties accept means the same here. Without the property the answer is yes.
 */
final class LegacyClientsCondition extends SpringBootCondition {

  static final String PROPERTY = "fluxgate.studio.mcp.legacy-clients.enabled";

  @Override
  public ConditionOutcome getMatchOutcome(
      ConditionContext context, AnnotatedTypeMetadata metadata) {
    boolean enabled =
        Binder.get(context.getEnvironment()).bind(PROPERTY, Boolean.class).orElse(Boolean.TRUE);
    return enabled
        ? ConditionOutcome.match("clients of older protocol revisions are served")
        : ConditionOutcome.noMatch("clients of older protocol revisions are switched off");
  }
}
