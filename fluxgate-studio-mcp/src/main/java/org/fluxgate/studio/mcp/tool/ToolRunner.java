package org.fluxgate.studio.mcp.tool;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator.ValidationResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.context.CallContext;
import org.fluxgate.studio.mcp.context.Caller;
import org.fluxgate.studio.mcp.context.UpstreamAccess;
import org.fluxgate.studio.mcp.ops.CallRateLimiter;
import org.fluxgate.studio.mcp.ops.ToolCallLog;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Runs one tool call for every server of this application, whatever protocol revision the client
 * speaks. The steps always come in the same order. First the caller must be present, then the rate
 * limit is counted, then the arguments are checked, then the upstream access must be granted, then
 * the body runs, then the size limit is applied, and at the end the call is written to the call
 * log. Whatever goes wrong becomes an error with one of the eight codes. No exception text, class
 * name or upstream body reaches the client.
 */
public final class ToolRunner {

  /** Label of the protocol revision of 2026 07 28 in the call log. */
  public static final String GENERATION_MODERN = "modern";

  /** Label of the older protocol revisions in the call log. */
  public static final String GENERATION_LEGACY = "legacy";

  private static final Logger log = LoggerFactory.getLogger(ToolRunner.class);
  private static final String META = "meta";
  private static final int LOGGED_DETAIL_LIMIT = 500;

  private final JsonMapper mapper;
  private final int maxResultBytes;
  private final CallRateLimiter limiter;
  private final ToolCallLog callLog;
  private final JsonSchemaValidator schemaValidator;

  public ToolRunner(
      JsonMapper mapper, int maxResultBytes, CallRateLimiter limiter, ToolCallLog callLog) {
    this.mapper = mapper;
    this.maxResultBytes = maxResultBytes;
    this.limiter = limiter;
    this.callLog = callLog;
    this.schemaValidator = McpJsonDefaults.getSchemaValidator();
  }

  /**
   * Runs the tool. The spec is the one that was found for the tool name inside the request, never
   * for a name taken from a header. The arguments are the raw map of the request and may be null.
   * The generation is a label for the call log.
   */
  public ToolOutcome run(
      ToolSpec spec,
      Map<String, Object> arguments,
      McpTransportContext transport,
      String generation) {
    long started = System.nanoTime();
    Caller caller = CallContext.caller(transport).orElse(null);
    Integer upstreamStatus = null;
    ToolOutcome outcome;
    try {
      ToolResult result = execute(spec, arguments, transport, caller);
      upstreamStatus = result.upstreamStatus();
      outcome = finish(spec, result);
    } catch (ToolFailure failure) {
      upstreamStatus = failure.upstreamStatus() == null ? upstreamStatus : failure.upstreamStatus();
      outcome = error(failure);
    } catch (Exception | StackOverflowError | LinkageError | AssertionError unexpected) {
      log.error("Tool {} failed in a way this server did not expect", spec.name(), unexpected);
      outcome = error(ToolFailure.unexpected());
    }
    callLog.record(
        new ToolCallLog.Entry(
            spec.name(),
            caller,
            generation,
            outcome.code(),
            upstreamStatus,
            (System.nanoTime() - started) / 1_000_000,
            outcome.text().getBytes(StandardCharsets.UTF_8).length,
            spec.arguments().stream().map(ArgumentSpec::name).toList(),
            arguments));
    return outcome;
  }

  private ToolResult execute(
      ToolSpec spec, Map<String, Object> arguments, McpTransportContext transport, Caller caller) {
    if (caller == null) {
      log.error("Tool {} was called without an authenticated caller", spec.name());
      throw ToolFailure.unexpected();
    }
    int retryAfterSeconds = limiter.tryAcquire(caller.subject());
    if (retryAfterSeconds > 0) {
      throw ToolFailure.rateLimited(retryAfterSeconds);
    }
    ToolArguments checked = ToolArguments.validate(spec.arguments(), arguments);
    UpstreamAccess access = CallContext.upstreamAccess(transport).orElse(null);
    if (access instanceof UpstreamAccess.Failed failed) {
      throw failed.kind() == UpstreamAccess.FailureKind.UNAVAILABLE
          ? ToolFailure.signInServiceUnavailable()
          : ToolFailure.serverMisconfigured();
    }
    if (!(access instanceof UpstreamAccess.Granted granted)) {
      log.error("Tool {} was called without an outcome of the token exchange", spec.name());
      throw ToolFailure.unexpected();
    }
    ToolResult result = spec.body().run(new ToolCall(checked, caller, granted, mapper));
    if (result == null) {
      throw new IllegalStateException("The body of the tool returned nothing");
    }
    return result;
  }

  // Adds the origin block, applies the size limit and checks the payload against its schema.
  private ToolOutcome finish(ToolSpec spec, ToolResult result) {
    ObjectNode payload = result.payload();
    payload.set(META, result.meta().toNode());
    String text = mapper.writeValueAsString(payload);
    if (tooLarge(text)) {
      text = shorten(spec, payload, result.meta());
    }
    ValidationResponse check = schemaValidator.validate(spec.outputSchema(), payload);
    if (!check.valid()) {
      throw new IllegalStateException(
          "The payload does not follow the output schema: "
              + TextSanitizer.clean(check.errorMessage(), LOGGED_DETAIL_LIMIT));
    }
    return ToolOutcome.success(text, payload);
  }

  private boolean tooLarge(String text) {
    return text.getBytes(StandardCharsets.UTF_8).length > maxResultBytes;
  }

  /**
   * Drops elements from the end of the main list until the JSON text fits the limit and marks the
   * result as truncated. The largest number of elements that fits is found by halving, because the
   * text only gets shorter when elements are dropped.
   */
  private String shorten(ToolSpec spec, ObjectNode payload, ResultMeta meta) {
    JsonNode list = spec.mainList() == null ? null : payload.get(spec.mainList());
    if (!(list instanceof ArrayNode array) || array.isEmpty()) {
      throw ToolFailure.resultTooLarge(spec.tooLargeHint());
    }
    List<JsonNode> all = new ArrayList<>();
    array.forEach(all::add);
    payload.set(META, meta.withTruncated(true).toNode());
    int low = 0;
    int high = all.size() - 1;
    int fitting = -1;
    String fittingText = null;
    while (low <= high) {
      int middle = (low + high) >>> 1;
      keep(array, all, middle);
      String candidate = mapper.writeValueAsString(payload);
      if (tooLarge(candidate)) {
        high = middle - 1;
      } else {
        fitting = middle;
        fittingText = candidate;
        low = middle + 1;
      }
    }
    if (fitting < 0) {
      throw ToolFailure.resultTooLarge(spec.tooLargeHint());
    }
    keep(array, all, fitting);
    return fittingText;
  }

  private static void keep(ArrayNode array, List<JsonNode> all, int count) {
    array.removeAll();
    for (int i = 0; i < count; i++) {
      array.add(all.get(i));
    }
  }

  private ToolOutcome error(ToolFailure failure) {
    ObjectNode root = mapper.createObjectNode();
    ObjectNode error = root.putObject("error");
    error.put("code", failure.code().wireName());
    error.put("message", failure.getMessage());
    if (failure.argument() != null) {
      error.put("argument", failure.argument());
    }
    if (failure.retryAfterSeconds() != null) {
      error.put("retryAfterSeconds", failure.retryAfterSeconds());
    }
    return ToolOutcome.failure(failure.code(), mapper.writeValueAsString(root));
  }
}
