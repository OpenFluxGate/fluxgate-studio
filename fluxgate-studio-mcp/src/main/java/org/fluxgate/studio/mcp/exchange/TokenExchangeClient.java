package org.fluxgate.studio.mcp.exchange;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.text.CauseName;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks the authorization server to exchange the token of a caller for a token that the Admin API
 * accepts. One exchange per call and no cache. The answer is sorted into one of four kinds, and no
 * text of a token ever becomes part of a reason.
 */
public final class TokenExchangeClient {

  private static final String GRANT_TYPE = "urn:ietf:params:oauth:grant-type:token-exchange";
  private static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Statuses that ask for another try later and say nothing about the setup. */
  private static final Set<Integer> TRY_LATER = Set.of(408, 425, 429);

  private final AuthorizationServerHttp http;
  private final URI tokenEndpoint;
  private final String authorization;
  private final String audience;

  public TokenExchangeClient(StudioMcpProperties.Exchange exchange, AuthorizationServerHttp http) {
    this.http = http;
    this.tokenEndpoint = URI.create(exchange.tokenEndpoint());
    this.audience = exchange.audience();
    String credentials =
        formEncode(exchange.clientId()) + ":" + formEncode(exchange.clientSecret());
    this.authorization =
        "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
  }

  /** What the authorization server said. */
  public sealed interface Answer {

    /** A token was returned. It is not verified yet. */
    final class Issued implements Answer {

      private final String accessToken;

      Issued(String accessToken) {
        this.accessToken = accessToken;
      }

      public String accessToken() {
        return accessToken;
      }

      @Override
      public String toString() {
        return "Issued";
      }
    }

    /** The authorization server does not accept the token of the caller any more. */
    record SubjectRejected() implements Answer {}

    /** No usable answer in time. */
    record Unavailable(String reason) implements Answer {}

    /** An answer that points to a mistake in the setup. */
    record Misconfigured(String reason) implements Answer {}
  }

  public Answer exchange(String subjectToken) {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("grant_type", GRANT_TYPE);
    form.put("subject_token", subjectToken);
    form.put("subject_token_type", ACCESS_TOKEN_TYPE);
    form.put("requested_token_type", ACCESS_TOKEN_TYPE);
    form.put("audience", audience);

    AuthorizationServerHttp.Answer answer;
    try {
      answer = http.postForm(tokenEndpoint, authorization, encode(form));
    } catch (AuthorizationServerHttp.AnswerTooLargeException e) {
      return new Answer.Misconfigured("the token endpoint sent an answer that is too large");
    } catch (IOException e) {
      return new Answer.Unavailable("the token endpoint gave no answer, " + CauseName.of(e));
    }
    return classify(answer);
  }

  private static Answer classify(AuthorizationServerHttp.Answer answer) {
    int status = answer.status();
    if (status >= 500 || TRY_LATER.contains(status)) {
      return new Answer.Unavailable("the token endpoint answered with status " + status);
    }
    JsonNode json = parse(answer.body());
    if (status == 200) {
      String token = text(json, "access_token");
      if (token == null || token.isBlank()) {
        return new Answer.Misconfigured("the token endpoint answer holds no access token");
      }
      return new Answer.Issued(token);
    }
    String error = text(json, "error");
    String description = text(json, "error_description");
    if ("invalid_grant".equals(error) || "invalid_token".equals(error)) {
      return new Answer.SubjectRejected();
    }
    if ("invalid_request".equals(error) && "Invalid token".equals(description)) {
      return new Answer.SubjectRejected();
    }
    return new Answer.Misconfigured(
        "the token endpoint answered with status "
            + status
            + ", error "
            + LogText.safe(error)
            + ", description "
            + LogText.safe(description));
  }

  private static JsonNode parse(String body) {
    if (body == null || body.isBlank()) {
      return null;
    }
    try {
      return JSON.readTree(body);
    } catch (JacksonException e) {
      return null;
    }
  }

  private static String text(JsonNode json, String name) {
    if (json == null || !json.isObject()) {
      return null;
    }
    JsonNode value = json.get(name);
    return value != null && value.isString() ? value.asString() : null;
  }

  private static byte[] encode(Map<String, String> form) {
    StringBuilder body = new StringBuilder();
    for (Map.Entry<String, String> entry : form.entrySet()) {
      if (body.length() > 0) {
        body.append('&');
      }
      body.append(formEncode(entry.getKey())).append('=').append(formEncode(entry.getValue()));
    }
    return body.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static String formEncode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
