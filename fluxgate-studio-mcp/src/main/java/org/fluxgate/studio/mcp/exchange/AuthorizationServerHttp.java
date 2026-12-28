package org.fluxgate.studio.mcp.exchange;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The only way this server talks to the authorization server. Every call has a connect timeout, a
 * time limit for the whole answer and a size limit for the body, and no redirect is followed.
 * Bodies are sent as bytes and nothing of a request or an answer is logged here.
 */
public final class AuthorizationServerHttp {

  /** Largest answer body that is read. Key sets and token answers are far smaller. */
  static final int MAX_ANSWER_BYTES = 1024 * 1024;

  private final HttpClient client;
  private final Duration readTimeout;
  private final Duration timeLimit;

  public AuthorizationServerHttp(Duration connectTimeout, Duration readTimeout) {
    this.client =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(connectTimeout)
            .build();
    this.readTimeout = readTimeout;
    this.timeLimit = connectTimeout.plus(readTimeout);
  }

  /** The time after which one request has given up. */
  Duration timeLimit() {
    return timeLimit;
  }

  /**
   * One answer of the authorization server. The body is text in UTF 8. It can hold a token, so the
   * text form of an answer leaves it out.
   */
  public record Answer(int status, String body) {

    @Override
    public String toString() {
      return "Answer[status=" + status + "]";
    }
  }

  /** Thrown when an answer body is larger than this server is willing to read. */
  public static final class AnswerTooLargeException extends IOException {

    private static final long serialVersionUID = 1L;

    AnswerTooLargeException() {
      super("The answer is larger than " + MAX_ANSWER_BYTES + " bytes");
    }
  }

  public Answer get(URI uri) throws IOException {
    HttpRequest request =
        HttpRequest.newBuilder(uri)
            .timeout(readTimeout)
            .header("Accept", "application/json, application/jwk-set+json")
            .GET()
            .build();
    return send(request);
  }

  /**
   * Posts a form. The credentials are the ready made value of the Authorization header. A form
   * whose connection was closed is sent once more.
   */
  public Answer postForm(URI uri, String authorization, byte[] form) throws IOException {
    HttpRequest request =
        HttpRequest.newBuilder(uri)
            .timeout(readTimeout)
            .header("Authorization", authorization)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(form))
            .build();
    try {
      return send(request);
    } catch (IOException e) {
      if (worthASecondTry(e)) {
        return send(request);
      }
      throw e;
    }
  }

  /**
   * The other side may close an idle connection at the moment in which it is used again. The client
   * of the JDK then sends a GET once more by itself, but no form. After a time limit, a refused
   * connection, an interruption or an answer that is too large nothing is sent again.
   */
  static boolean worthASecondTry(IOException failure) {
    return !(failure instanceof HttpTimeoutException
        || failure instanceof ConnectException
        || failure instanceof InterruptedIOException
        || failure instanceof AnswerTooLargeException);
  }

  /** Releases the connections and the threads of the client. */
  public void close() {
    client.shutdownNow();
  }

  private Answer send(HttpRequest request) throws IOException {
    CompletableFuture<HttpResponse<byte[]>> pending =
        client.sendAsync(request, info -> new BoundedBody());
    try {
      HttpResponse<byte[]> response = pending.get(timeLimit.toMillis(), TimeUnit.MILLISECONDS);
      return new Answer(response.statusCode(), new String(response.body(), StandardCharsets.UTF_8));
    } catch (TimeoutException e) {
      pending.cancel(true);
      throw new HttpTimeoutException("No complete answer within the time limit");
    } catch (InterruptedException e) {
      pending.cancel(true);
      Thread.currentThread().interrupt();
      throw new InterruptedIOException("Interrupted while waiting for the answer");
    } catch (ExecutionException e) {
      throw asIoException(e.getCause());
    }
  }

  private static IOException asIoException(Throwable cause) {
    for (Throwable current = cause; current != null; current = current.getCause()) {
      if (current instanceof AnswerTooLargeException tooLarge) {
        return tooLarge;
      }
    }
    if (cause instanceof IOException io) {
      return io;
    }
    return new IOException("The request failed", cause);
  }

  /** Collects the body and gives up as soon as it grows beyond the limit. */
  private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {

    private final CompletableFuture<byte[]> body = new CompletableFuture<>();
    private final ByteArrayOutputStream collected = new ByteArrayOutputStream();
    private Flow.Subscription subscription;

    @Override
    public CompletionStage<byte[]> getBody() {
      return body;
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
      this.subscription = subscription;
      subscription.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(List<ByteBuffer> buffers) {
      for (ByteBuffer buffer : buffers) {
        if (collected.size() + buffer.remaining() > MAX_ANSWER_BYTES) {
          subscription.cancel();
          body.completeExceptionally(new AnswerTooLargeException());
          return;
        }
        byte[] chunk = new byte[buffer.remaining()];
        buffer.get(chunk);
        collected.write(chunk, 0, chunk.length);
      }
    }

    @Override
    public void onError(Throwable failure) {
      body.completeExceptionally(failure);
    }

    @Override
    public void onComplete() {
      body.complete(collected.toByteArray());
    }
  }
}
