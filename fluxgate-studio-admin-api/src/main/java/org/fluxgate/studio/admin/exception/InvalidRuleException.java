package org.fluxgate.studio.admin.exception;

/** Exception thrown when rule validation fails. */
public class InvalidRuleException extends StudioException {

  private final String field;
  private final String reason;
  private final String code;

  public InvalidRuleException(String message) {
    super(message);
    this.field = null;
    this.reason = message;
    this.code = null;
  }

  public InvalidRuleException(String field, String message) {
    this(field, message, null);
  }

  /** The code lets a client explain the refusal in its own words. */
  public InvalidRuleException(String field, String message, String code) {
    super(String.format("Invalid field '%s': %s", field, message));
    this.field = field;
    this.reason = message;
    this.code = code;
  }

  public String getField() {
    return field;
  }

  /** The refusal without the field prefix of the message. */
  public String getReason() {
    return reason;
  }

  public String getCode() {
    return code;
  }
}
