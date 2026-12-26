package org.fluxgate.studio.mcp.security;

import jakarta.servlet.ServletException;
import java.io.IOException;
import java.nio.ByteBuffer;
import org.apache.catalina.AccessLog;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.apache.coyote.ActionCode;
import org.apache.tomcat.util.net.ApplicationBufferHandler;

/**
 * Never waits for a request body that nobody read. The web server would wait for the rest of an
 * announced body after the answer and keep a worker busy with that, so a party without a token
 * could hold every worker with bodies that it never sends. What has arrived of a body with a length
 * is taken, so that an ordinary client keeps its connection. When a part is still missing, the
 * connection ends right after the answer, and an answer that has not left yet says so. A body in
 * chunks is not taken, because reading a chunk that was announced and never sent would wait.
 */
final class UnreadBodyValve extends ValveBase implements AccessLog {

  /** The web server itself stops at the same size when it takes a body that nobody wants. */
  private static final long MOST_TAKEN = 2L * 1024 * 1024;

  UnreadBodyValve() {
    super(true);
  }

  @Override
  public void invoke(Request request, Response response) throws IOException, ServletException {
    getNext().invoke(request, response);
    giveUpTheRest(request.getCoyoteRequest(), response);
  }

  /**
   * The web server answers a request for the server as a whole, which is OPTIONS with a star,
   * before it asks any valve. Only a valve that keeps an access log hears of it, and does so while
   * the answer can still be changed. That is why this valve passes for one.
   */
  @Override
  public void log(Request request, Response response, long time) {
    if ("*".equals(request.getRequestURI())) {
      try {
        giveUpTheRest(request.getCoyoteRequest(), response);
      } catch (IOException gone) {
        // The other side left, so the connection ends anyway.
      }
    }
  }

  @Override
  public boolean getRequestAttributesEnabled() {
    return false;
  }

  @Override
  public void setRequestAttributesEnabled(boolean enabled) {
    // Nothing is written here, so the attributes have no use.
  }

  private static void giveUpTheRest(org.apache.coyote.Request request, Response response)
      throws IOException {
    long announced = announcedLength(request);
    if (announced > 0 && announced <= MOST_TAKEN) {
      takeWhatArrived(request);
    }
    if (request.isFinished()) {
      return;
    }
    response.setHeader("Connection", "close");
    // The web server counts the next step as an error and would turn a good answer that is not
    // sent yet into status 500. So the answer leaves first.
    response.finishResponse();
    request.action(ActionCode.DISABLE_SWALLOW_INPUT, null);
  }

  // A length that is no number, or that is there twice, has been refused already. Asking for it
  // fails each time, and the web server would write that failure into the log for every request.
  private static long announcedLength(org.apache.coyote.Request request) {
    try {
      return request.getContentLengthLong();
    } catch (IllegalArgumentException unreadable) {
      return -1;
    }
  }

  private static void takeWhatArrived(org.apache.coyote.Request request) {
    Discard discard = new Discard();
    try {
      while (!request.isFinished() && hasMore(request)) {
        request.doRead(discard);
      }
    } catch (IOException | IllegalArgumentException unreadable) {
      // The other side left, or the head was too long, and then the web server refuses to look for
      // the body. The body stays unfinished, so the connection is given up.
    }
  }

  /** Asks the connection without waiting for it. */
  private static boolean hasMore(org.apache.coyote.Request request) {
    request.action(ActionCode.AVAILABLE, Boolean.TRUE);
    return request.getAvailable() > 0;
  }

  /** Takes the pieces of a body and has no use for them. */
  private static final class Discard implements ApplicationBufferHandler {

    private ByteBuffer piece;

    @Override
    public void setByteBuffer(ByteBuffer buffer) {
      piece = buffer;
    }

    /** The web server asks for the piece again when it also holds the start of the next request. */
    @Override
    public ByteBuffer getByteBuffer() {
      return piece;
    }

    @Override
    public void expand(int size) {
      // Nothing is collected, so nothing has to grow.
    }
  }
}
