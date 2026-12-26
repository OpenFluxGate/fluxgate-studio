package org.fluxgate.studio.mcp.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Keeps request bodies inside their limits, for every request and in front of the security filters.
 * A body that is larger than the configured limit is refused with status 413. A request that
 * announces its length is refused before anything is read. A request without a length is counted
 * while it is read, and the answer is turned into 413 as soon as the count passes the limit. The
 * same status refuses the body of every request that is no POST, because no other request needs one
 * here and the health endpoint would read and parse it for anybody. All bodies together share a
 * stock of room, and a request that finds none is answered 503. Nothing is read by this filter
 * itself.
 */
public final class RequestSizeFilter implements Filter {

  private final long maxBytes;
  private final BodyStock stock;

  public RequestSizeFilter(long maxBytes) {
    this.maxBytes = maxBytes;
    this.stock = new BodyStock(maxBytes);
  }

  @Override
  public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    HttpServletRequest httpRequest = (HttpServletRequest) request;
    HttpServletResponse httpResponse = (HttpServletResponse) response;
    long announced = httpRequest.getContentLengthLong();
    if (announced > maxBytes || carriesUnwantedBody(httpRequest, announced)) {
      EarlyRefusal.tooLarge(httpRequest, httpResponse);
      return;
    }
    BodyStock.Share share = stock.share();
    try {
      if (announced < 0) {
        countWhileRead(new CountingRequest(httpRequest, maxBytes, share), httpResponse, chain);
      } else if (share.growTo(announced)) {
        chain.doFilter(request, response);
      } else {
        EarlyRefusal.busy(httpRequest, httpResponse);
      }
    } finally {
      share.giveBack();
    }
  }

  private static boolean carriesUnwantedBody(HttpServletRequest request, long announced) {
    return !"POST".equals(request.getMethod())
        && (announced > 0 || request.getHeader("Transfer-Encoding") != null);
  }

  private static void countWhileRead(
      CountingRequest request, HttpServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    try {
      chain.doFilter(request, response);
    } catch (IOException | ServletException | RuntimeException failure) {
      if (!request.tooLarge() && !request.withoutRoom()) {
        throw failure;
      }
    }
    if (response.isCommitted()) {
      return;
    }
    if (request.tooLarge()) {
      response.reset();
      EarlyRefusal.tooLarge(request, response);
    } else if (request.withoutRoom()) {
      response.reset();
      EarlyRefusal.busy(request, response);
    }
  }

  /** Thrown to the reader of a body when the rest of the body may not be read. */
  static final class BodyRefusedException extends IOException {

    private static final long serialVersionUID = 1L;

    BodyRefusedException(String reason) {
      super(reason);
    }
  }

  /** A request whose body can be read only up to the limit and only as long as there is room. */
  private static final class CountingRequest extends HttpServletRequestWrapper {

    private final long maxBytes;
    private final BodyStock.Share share;
    private CountingStream stream;
    private BufferedReader reader;

    CountingRequest(HttpServletRequest request, long maxBytes, BodyStock.Share share) {
      super(request);
      this.maxBytes = maxBytes;
      this.share = share;
    }

    boolean tooLarge() {
      return stream != null && stream.tooLarge;
    }

    boolean withoutRoom() {
      return stream != null && stream.withoutRoom;
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
      if (stream == null) {
        stream = new CountingStream(super.getInputStream(), maxBytes, share);
      }
      return stream;
    }

    @Override
    public BufferedReader getReader() throws IOException {
      if (reader == null) {
        String encoding = getCharacterEncoding();
        Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
        reader = new BufferedReader(new InputStreamReader(getInputStream(), charset));
      }
      return reader;
    }
  }

  private static final class CountingStream extends ServletInputStream {

    private final ServletInputStream delegate;
    private final long maxBytes;
    private final BodyStock.Share share;
    private long count;
    private boolean tooLarge;
    private boolean withoutRoom;

    CountingStream(ServletInputStream delegate, long maxBytes, BodyStock.Share share) {
      this.delegate = delegate;
      this.maxBytes = maxBytes;
      this.share = share;
    }

    private void counted(long read) throws IOException {
      if (read > 0) {
        count += read;
      }
      if (count > maxBytes) {
        tooLarge = true;
        throw new BodyRefusedException("The request body is larger than the limit");
      }
      if (!share.growTo(count)) {
        withoutRoom = true;
        throw new BodyRefusedException("There is no room for the request body");
      }
    }

    @Override
    public int read() throws IOException {
      int value = delegate.read();
      counted(value < 0 ? 0 : 1);
      return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int read = delegate.read(buffer, offset, length);
      counted(read);
      return read;
    }

    @Override
    public boolean isFinished() {
      return delegate.isFinished();
    }

    @Override
    public boolean isReady() {
      return delegate.isReady();
    }

    @Override
    public void setReadListener(ReadListener listener) {
      delegate.setReadListener(listener);
    }

    @Override
    public void close() throws IOException {
      delegate.close();
    }
  }
}
