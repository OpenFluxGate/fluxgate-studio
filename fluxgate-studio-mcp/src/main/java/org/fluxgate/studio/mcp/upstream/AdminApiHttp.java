package org.fluxgate.studio.mcp.upstream;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.text.CauseName;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The only way this server talks to the Admin API. A call names one of the nine endpoints, and the
 * address comes from the configuration alone, so no caller can pass a path or an address. Every
 * call sends the token it was given as the bearer and nothing else that identifies anybody. No
 * redirect is followed, the whole call has a time limit, and a body above the size limit is refused
 * without being parsed. A large body needs a place, so that many of them at once cannot fill the
 * heap. Every failure leaves this class as a tool failure. Only the client classes of this package
 * can start a call.
 */
@Component
public final class AdminApiHttp implements AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(AdminApiHttp.class);
  private static final Pattern PATH_ID = Pattern.compile("[A-Za-z0-9_.-]{1,128}");
  private static final Pattern BEARER = Pattern.compile("[A-Za-z0-9._~+/=-]+");
  private static final char[] HEX = "0123456789ABCDEF".toCharArray();

  // A body up to this size is read and parsed without a place.
  private static final int SMALL_BODY_BYTES = 128 * 1024;
  private static final long ONE_SECOND_NANOS = Duration.ofSeconds(1).toNanos();

  private final String baseUrl;
  private final int maxResponseBytes;
  private final Duration timeLimit;
  private final HttpClient httpClient;
  private final RestClient rest;
  private final JsonMapper mapper;
  private final Clock clock;
  private final LargeAnswerPlaces largeAnswers;

  @Autowired
  public AdminApiHttp(
      StudioMcpProperties properties,
      @Qualifier("mcpServerJsonMapper") JsonMapper mapper,
      Clock clock) {
    this(
        properties.adminApi(),
        mapper,
        clock,
        LargeAnswerPlaces.forHeap(
            Runtime.getRuntime().maxMemory(), properties.adminApi().maxResponseBytes()));
  }

  AdminApiHttp(
      StudioMcpProperties.AdminApi settings,
      JsonMapper mapper,
      Clock clock,
      LargeAnswerPlaces largeAnswers) {
    this.baseUrl = settings.baseUrl();
    this.maxResponseBytes = settings.maxResponseBytes();
    this.timeLimit = settings.timeout();
    this.httpClient =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(settings.connectTimeout())
            .build();
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
    factory.setReadTimeout(timeLimit);
    this.rest =
        RestClient.builder()
            .requestFactory(factory)
            .requestInterceptor(AdminApiHttp::repeatLostPost)
            .build();
    this.mapper = mapper;
    this.clock = clock;
    this.largeAnswers = largeAnswers;
  }

  /** Starts the description of one call to the given endpoint. */
  static Call call(AdminEndpoint endpoint) {
    return new Call(endpoint);
  }

  /** One call in the making. The endpoint is fixed, only its variable parts can be set. */
  static final class Call {

    private final AdminEndpoint endpoint;
    private String id;
    private final List<String> query = new ArrayList<>();
    private JsonNode body;

    private Call(AdminEndpoint endpoint) {
      this.endpoint = endpoint;
    }

    /**
     * The identifier inside the path. It must be made of letters, digits, dots, underscores and
     * hyphens and must not be a dot name. In the call for one rule it must not be the word that
     * asks for every rule. A tool checks its input before, so a value that fails here is a mistake
     * in this server.
     */
    Call id(String value) {
      if (value == null
          || !PATH_ID.matcher(value).matches()
          || value.equals(".")
          || value.equals("..")
          || (endpoint == AdminEndpoint.RULE && value.equals(AdminEndpoint.EXPORT_PATH))) {
        throw new IllegalArgumentException("The identifier cannot be used inside a path");
      }
      this.id = value;
      return this;
    }

    /** Adds a query parameter. A null value leaves the parameter out. */
    Call query(String name, String value) {
      if (value != null) {
        query.add(encode(name) + "=" + encode(value));
      }
      return this;
    }

    Call query(String name, long value) {
      return query(name, Long.toString(value));
    }

    /** The JSON body of a POST call. */
    Call body(JsonNode json) {
      this.body = json;
      return this;
    }

    URI uri(String baseUrl) {
      if (endpoint.hasId() != (id != null)) {
        throw new IllegalStateException("The call does not fit the path of its endpoint");
      }
      String path =
          id == null
              ? endpoint.pathTemplate()
              : endpoint.pathTemplate().replace(AdminEndpoint.ID_PLACEHOLDER, encode(id));
      return URI.create(baseUrl + path + (query.isEmpty() ? "" : "?" + String.join("&", query)));
    }
  }

  /**
   * Encodes every byte that is not a letter, a digit, a hyphen, a dot, an underscore or a tilde. A
   * value therefore arrives at the Admin API exactly as it was given, whatever it holds.
   */
  static String encode(String value) {
    StringBuilder encoded = new StringBuilder(value.length() + 16);
    for (byte current : value.getBytes(StandardCharsets.UTF_8)) {
      int code = current & 0xFF;
      boolean unreserved =
          (code >= 'A' && code <= 'Z')
              || (code >= 'a' && code <= 'z')
              || (code >= '0' && code <= '9')
              || code == '-'
              || code == '.'
              || code == '_'
              || code == '~';
      if (unreserved) {
        encoded.append((char) code);
      } else {
        encoded.append('%').append(HEX[code >> 4]).append(HEX[code & 0x0F]);
      }
    }
    return encoded.toString();
  }

  // A body that is too large is not kept.
  private record Answer(int status, byte[] body, boolean oversized) {

    boolean hasBody() {
      return oversized || body.length > 0;
    }
  }

  /**
   * Sends the call with the token as the bearer and returns the JSON of a successful answer. Every
   * other outcome is a tool failure as the mapping of this package decides.
   */
  Fetched<JsonNode> send(Call call, String token) {
    AdminEndpoint endpoint = call.endpoint;
    if (token == null || !BEARER.matcher(token).matches()) {
      log.error("The exchanged token is not a bearer token that can be sent in a header");
      throw ToolFailure.serverMisconfigured();
    }
    URI uri = call.uri(baseUrl);
    try (LargeAnswerPlaces.Held places = largeAnswers.forCall(timeLimit)) {
      Answer answer = exchange(call, uri, token, places);
      JsonNode json = parse(endpoint, answer.body(), places);
      if (answer.status() < 200 || answer.status() > 299) {
        throw UpstreamErrorMapping.forStatus(
            endpoint, answer.status(), answer.hasBody(), message(json));
      }
      if (answer.oversized()) {
        throw UpstreamErrorMapping.oversized(endpoint, answer.status());
      }
      if (json == null) {
        throw UpstreamErrorMapping.unreadable(endpoint, answer.status());
      }
      return new Fetched<>(json, endpoint.source(), clock.instant(), answer.status());
    }
  }

  private Answer exchange(Call call, URI uri, String token, LargeAnswerPlaces.Held places) {
    AdminEndpoint endpoint = call.endpoint;
    try {
      RestClient.RequestBodySpec request =
          rest.method(HttpMethod.valueOf(endpoint.method()))
              .uri(uri)
              .headers(
                  headers -> {
                    headers.setBearerAuth(token);
                    headers.setAccept(List.of(MediaType.APPLICATION_JSON));
                  });
      if (call.body != null) {
        request.contentType(MediaType.APPLICATION_JSON).body(mapper.writeValueAsBytes(call.body));
      }
      return request.exchange((sent, response) -> read(endpoint, response, places), true);
    } catch (ToolFailure noPlace) {
      throw noPlace;
    } catch (ResourceAccessException failure) {
      throw UpstreamErrorMapping.unreachable(endpoint, CauseName.of(failure));
    } catch (RuntimeException failure) {
      // The HTTP client also throws exceptions of its own, for a head that it cannot read.
      throw UpstreamErrorMapping.failedCall(endpoint, CauseName.of(failure));
    }
  }

  // The HTTP client sends a GET again by itself when the other side has just closed the kept
  // connection, but never a POST. The one POST of this server changes nothing, so it is sent once
  // more as well. A second try has the whole time limit again, so a late loss is not repeated.
  static ClientHttpResponse repeatLostPost(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    long started = System.nanoTime();
    try {
      return execution.execute(request, body);
    } catch (IOException failure) {
      boolean lostAtOnce =
          !(failure instanceof HttpTimeoutException)
              && !(failure instanceof ConnectException)
              && !Thread.currentThread().isInterrupted()
              && System.nanoTime() - started < ONE_SECOND_NANOS;
      if (lostAtOnce && HttpMethod.POST.equals(request.getMethod())) {
        return execution.execute(request, body);
      }
      throw failure;
    }
  }

  // Reads one byte more than the limit allows, which is enough to know that a body is too large.
  // The body is closed here, because closing the response alone would read it to its end first.
  private Answer read(
      AdminEndpoint endpoint, ClientHttpResponse response, LargeAnswerPlaces.Held places)
      throws IOException {
    int status = response.getStatusCode().value();
    int readable = (int) Math.min((long) maxResponseBytes + 1, Integer.MAX_VALUE);
    try (InputStream body = response.getBody()) {
      if (response.getHeaders().getContentLength() > maxResponseBytes) {
        return new Answer(status, new byte[0], true);
      }
      byte[] text = body.readNBytes(Math.min(SMALL_BODY_BYTES + 1, readable));
      if (text.length > SMALL_BODY_BYTES) {
        if (!places.takeText()) {
          throw UpstreamErrorMapping.noPlace(endpoint);
        }
        InputStream whole = new SequenceInputStream(new ByteArrayInputStream(text), body);
        text = whole.readNBytes(readable);
      }
      return text.length > maxResponseBytes
          ? new Answer(status, new byte[0], true)
          : new Answer(status, text, false);
    }
  }

  // The JSON of a body, or null when the body is empty or no JSON.
  private JsonNode parse(AdminEndpoint endpoint, byte[] body, LargeAnswerPlaces.Held places) {
    if (body.length > SMALL_BODY_BYTES && !places.takeTree()) {
      throw UpstreamErrorMapping.noPlace(endpoint);
    }
    try {
      JsonNode json = mapper.readTree(body);
      return json == null || json.isMissingNode() ? null : json;
    } catch (JacksonException notJson) {
      return null;
    }
  }

  // The message of an error body of the Admin API, which repeats the status as well. The body of
  // an API gateway can have a message too, but no status.
  private static String message(JsonNode json) {
    JsonNode message = json != null && json.path("status").isNumber() ? json.get("message") : null;
    return message != null && message.isString() ? message.stringValue() : null;
  }

  /** Releases the connections and the threads of the client. */
  @Override
  public void close() {
    httpClient.shutdownNow();
  }
}
