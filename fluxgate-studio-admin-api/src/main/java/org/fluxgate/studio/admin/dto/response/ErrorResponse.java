package org.fluxgate.studio.admin.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

/** Standard error response DTO. The code is set only where a client has to tell refusals apart. */
public record ErrorResponse(
    int status,
    String error,
    String message,
    String path,
    Instant timestamp,
    List<String> details,
    @JsonInclude(JsonInclude.Include.NON_NULL) String code) {

  public ErrorResponse(int status, String error, String message, String path) {
    this(status, error, message, path, null);
  }

  public ErrorResponse(
      int status, String error, String message, String path, List<String> details) {
    this(status, error, message, path, details, null);
  }

  public ErrorResponse(
      int status, String error, String message, String path, List<String> details, String code) {
    this(status, error, message, path, Instant.now(), details, code);
  }
}
