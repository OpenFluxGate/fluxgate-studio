package org.fluxgate.studio.mcp.config;

import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Tells whether this server has tools that prepare a change. It has them when the settings name the
 * address of the console. Whether that address can be right is checked with the other settings.
 */
public final class ChangesArePrepared extends SpringBootCondition {

  static final String PROPERTY = "fluxgate.studio.mcp.changes.console-url";

  @Override
  public ConditionOutcome getMatchOutcome(
      ConditionContext context, AnnotatedTypeMetadata metadata) {
    String console = Binder.get(context.getEnvironment()).bind(PROPERTY, String.class).orElse("");
    return console.isBlank()
        ? ConditionOutcome.noMatch("the address of the console is not set")
        : ConditionOutcome.match("the address of the console is set");
  }
}
