package org.fluxgate.studio.mcp.tool;

/**
 * A failure that the caller of a tool is told about. Every message is a fixed English sentence
 * written for a model that will read it. The sentences live in this class, except the rules for one
 * argument and the hint of a tool whose result is too large. A failure never carries an exception
 * text, a class name or anything an upstream service wrote, except the cleaned message of a request
 * that the Admin API rejected.
 */
public final class ToolFailure extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final ToolErrorCode code;
  private final String argument;
  private final Integer retryAfterSeconds;
  private final Integer upstreamStatus;

  private ToolFailure(
      ToolErrorCode code,
      String message,
      String argument,
      Integer retryAfterSeconds,
      Integer upstreamStatus) {
    super(message, null, false, false);
    this.code = code;
    this.argument = argument;
    this.retryAfterSeconds = retryAfterSeconds;
    this.upstreamStatus = upstreamStatus;
  }

  private static ToolFailure of(ToolErrorCode code, String message) {
    return new ToolFailure(code, message, null, null, null);
  }

  /** A violation of the rules for one argument. The sentence starts with the argument name. */
  public static ToolFailure invalidArgument(String argument, String rule) {
    return new ToolFailure(
        ToolErrorCode.INVALID_ARGUMENT, argument + " " + rule, argument, null, null);
  }

  /** An argument that the tool does not know. The accepted names are listed for the caller. */
  public static ToolFailure unknownArgument(String argument, String acceptedNames) {
    String message =
        acceptedNames.isEmpty()
            ? "This tool takes no arguments."
            : "Unknown argument. This tool accepts: " + acceptedNames + ".";
    return new ToolFailure(ToolErrorCode.INVALID_ARGUMENT, message, argument, null, null);
  }

  /**
   * The address of a prepared change got longer than browsers, messengers and the sign in of Studio
   * carry safely.
   */
  public static ToolFailure changeTooLong(int maxCharacters) {
    return of(
        ToolErrorCode.INVALID_ARGUMENT,
        "The address of this change would be longer than "
            + maxCharacters
            + " characters. Use a shorter name, or prepare a part of the changes and the rest after"
            + " that part was saved. An administrator can also make the change in Studio itself.");
  }

  /** The Admin API answered 400 with a message. What is left of it after cleaning is added. */
  public static ToolFailure rejectedByAdminApi(String cleanedMessage) {
    String message =
        cleanedMessage.isEmpty()
            ? "The Studio Admin API rejected the request."
            : "The Studio Admin API rejected the request: " + cleanedMessage;
    return of(ToolErrorCode.INVALID_ARGUMENT, message);
  }

  public static ToolFailure menuSwitchedOff() {
    return of(
        ToolErrorCode.ACCESS_DENIED,
        "This menu is switched off in Studio for the role that this server uses. Call"
            + " fluxgate_get_access to see which tools work.");
  }

  public static ToolFailure roleNotAllowed() {
    return of(
        ToolErrorCode.ACCESS_DENIED,
        "The access that this server has for you in Studio does not allow this. An operator has to"
            + " check the roles of your account.");
  }

  public static ToolFailure ruleNotFound() {
    return of(ToolErrorCode.NOT_FOUND, "No rule with this id. Check ruleId and ruleSetId.");
  }

  public static ToolFailure notPublished() {
    return of(
        ToolErrorCode.NOT_PUBLISHED,
        "No published policy for this rule set id. It was never published or the id does not"
            + " exist. Services that load the stored rules can still enforce limits.");
  }

  public static ToolFailure ambiguousRule() {
    return of(
        ToolErrorCode.AMBIGUOUS_RULE,
        "Several rule sets contain a rule with this id. Pass ruleSetId.");
  }

  public static ToolFailure rateLimited(int retryAfterSeconds) {
    return new ToolFailure(
        ToolErrorCode.RATE_LIMITED,
        "The limit of tool calls per minute is reached. Wait for the number of seconds given in"
            + " retryAfterSeconds and try again.",
        null,
        Math.max(1, retryAfterSeconds),
        null);
  }

  /** The Admin API answered 503 to a call for monitoring data. */
  public static ToolFailure monitoringUnavailable() {
    return of(
        ToolErrorCode.BACKEND_UNAVAILABLE,
        "Studio monitoring data is not available right now. The Admin API needs a few minutes to"
            + " prepare it after a restart, and also when a range in the past is asked for the"
            + " first time. Try the same call again in a minute. If it still fails after five"
            + " minutes, an operator has to check the log of the Studio Admin API.");
  }

  /** The Admin API answered 503 to any other call. */
  public static ToolFailure storageUnavailable() {
    return of(
        ToolErrorCode.BACKEND_UNAVAILABLE,
        "Studio storage is not available right now. If this does not pass, an operator has to check"
            + " the log of the Studio Admin API.");
  }

  public static ToolFailure adminApiUnreachable() {
    return of(ToolErrorCode.BACKEND_UNAVAILABLE, "The Studio Admin API did not answer in time.");
  }

  /** A proxy in front of the Admin API did not pass the call on. */
  public static ToolFailure stoppedByProxy() {
    return of(
        ToolErrorCode.BACKEND_UNAVAILABLE,
        "The Studio Admin API cannot be reached right now. Try again in a little while.");
  }

  public static ToolFailure adminApiFailed() {
    return of(ToolErrorCode.BACKEND_ERROR, "The Studio Admin API failed to answer the request.");
  }

  /**
   * The Admin API answered with more bytes than this server reads. The argument is the one that
   * makes the answer smaller, or null when the tool has none.
   */
  public static ToolFailure adminApiAnswerTooLarge(String argument) {
    String wayOut =
        argument == null
            ? "An operator has to raise the limit."
            : "Ask again with a smaller " + argument + ".";
    return of(
        ToolErrorCode.BACKEND_ERROR,
        "The answer of the Studio Admin API is larger than this server accepts. " + wayOut);
  }

  public static ToolFailure signInServiceUnavailable() {
    return of(
        ToolErrorCode.BACKEND_UNAVAILABLE,
        "The sign in service is not available right now. Try again in a little while.");
  }

  public static ToolFailure serverMisconfigured() {
    return of(
        ToolErrorCode.BACKEND_ERROR,
        "The server is not set up correctly. An operator has to check its log.");
  }

  /** The hint is the sentence of a tool that says what helps, or null when it has none. */
  public static ToolFailure resultTooLarge(String hint) {
    String message = "The result is larger than the configured limit.";
    return of(ToolErrorCode.BACKEND_ERROR, hint == null ? message : message + " " + hint);
  }

  /** Anything that this server did not expect. The cause is in the server log only. */
  public static ToolFailure unexpected() {
    return of(ToolErrorCode.BACKEND_ERROR, "The server could not complete the request.");
  }

  /** The same failure for a member of a list. The sentence still starts with the name. */
  ToolFailure inside(String place) {
    return new ToolFailure(
        code,
        place + "." + getMessage(),
        place + "." + argument,
        retryAfterSeconds,
        upstreamStatus);
  }

  /** The same failure with the HTTP status of the Admin API answer that caused it. */
  public ToolFailure withUpstreamStatus(int status) {
    return new ToolFailure(code, getMessage(), argument, retryAfterSeconds, status);
  }

  public ToolErrorCode code() {
    return code;
  }

  /** The name of the argument the failure is about, or null. */
  public String argument() {
    return argument;
  }

  /** Seconds to wait before the next call, set only for a rate limit refusal. */
  public Integer retryAfterSeconds() {
    return retryAfterSeconds;
  }

  /** The HTTP status of the Admin API answer behind the failure, or null. */
  public Integer upstreamStatus() {
    return upstreamStatus;
  }
}
