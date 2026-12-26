package org.fluxgate.studio.mcp.exchange;

import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.JWKSetUnavailableException;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The key set that was fetched last, and the rules for fetching it again. One request at a time
 * fetches, and a pause follows every fetch, however many requests ask for a key that nobody knows.
 * While the address fails, the last set stays in use for a limited time. A key is reported as
 * unknown only after a fetch that worked. In every other case the source reports that it is not
 * available, because the key may be in the set that did not arrive.
 */
final class KeptKeySet implements JWKSource<SecurityContext> {

  /** Gets the key set from its address. */
  interface Fetch {
    JWKSet get() throws IOException;
  }

  /** How long a set is used without asking. */
  private static final Duration REFRESH_AFTER = Duration.ofMinutes(5);

  /** How long a set stays in use while the address fails. */
  private static final Duration USABLE_FOR = Duration.ofHours(1);

  /** Shortest time between the end of a fetch and the start of the next one. */
  private static final Duration PAUSE = Duration.ofSeconds(5);

  /** Longest wait for the fetch of another request while other callers can still be served. */
  private static final Duration SHORT_WAIT = Duration.ofMillis(500);

  private static final Logger log = LoggerFactory.getLogger(KeptKeySet.class);

  /** All that is known after a fetch. It is replaced as a whole. */
  private record State(JWKSet keys, long fetchedAt, boolean lastFetchWorked, long nextFetchAt) {}

  private final Fetch address;
  private final Duration longWait;
  private final LongSupplier nanos;
  private final ReentrantLock fetching = new ReentrantLock();
  private volatile State state;

  /**
   * The longest fetch is the time after which a fetch gives up by itself. The time source counts
   * nanoseconds and never goes back, so a change of the wall clock has no effect here.
   */
  KeptKeySet(Fetch address, Duration longestFetch, LongSupplier nanos) {
    this.address = address;
    this.longWait = longestFetch.plus(SHORT_WAIT);
    this.nanos = nanos;
    long now = nanos.getAsLong();
    // An empty set that is too old from the start, so the first request fetches.
    this.state = new State(new JWKSet(), now - USABLE_FOR.toNanos(), false, now);
  }

  @Override
  public List<JWK> get(JWKSelector wanted, SecurityContext context) throws KeySourceException {
    State seen = state;
    List<JWK> known = select(wanted, seen);
    if (!known.isEmpty() && younger(seen, REFRESH_AFTER)) {
      return known;
    }
    boolean settled = refresh(longestWait(seen, known));
    State latest = state;
    List<JWK> found = select(wanted, latest);
    if (found.isEmpty() && !(settled && latest.lastFetchWorked())) {
      throw new JWKSetUnavailableException("The signing keys are not available");
    }
    return found;
  }

  /**
   * A request whose key is known never waits for another one. While no usable set is there, nobody
   * can be served, so a request waits as long as one fetch can take.
   */
  private Duration longestWait(State seen, List<JWK> known) {
    if (!known.isEmpty()) {
      return Duration.ZERO;
    }
    return younger(seen, USABLE_FOR) ? SHORT_WAIT : longWait;
  }

  /**
   * Fetches when the pause is over. The result is false when the fetch of another request did not
   * end in time, so nobody knows yet what it brings.
   */
  private boolean refresh(Duration longestWait) {
    try {
      if (!fetching.tryLock(longestWait.toMillis(), TimeUnit.MILLISECONDS)) {
        return false;
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
    try {
      if (nanos.getAsLong() - state.nextFetchAt() >= 0) {
        fetch();
      }
      return true;
    } finally {
      fetching.unlock();
    }
  }

  private void fetch() {
    State before = state;
    try {
      JWKSet keys = address.get();
      long now = nanos.getAsLong();
      state = new State(keys, now, true, now + PAUSE.toNanos());
    } catch (IOException | RuntimeException failure) {
      long now = nanos.getAsLong();
      state = new State(before.keys(), before.fetchedAt(), false, now + PAUSE.toNanos());
      log.warn(
          "The signing keys could not be fetched, {}. {}",
          LogText.safe(failure.getMessage()),
          younger(before, USABLE_FOR)
              ? "The known keys stay in use for now"
              : "No token can be checked until this works");
    }
  }

  private List<JWK> select(JWKSelector wanted, State from) {
    return younger(from, USABLE_FOR) ? wanted.select(from.keys()) : List.of();
  }

  // The difference is right even when the number of the time source overflows.
  private boolean younger(State set, Duration limit) {
    return nanos.getAsLong() - set.fetchedAt() < limit.toNanos();
  }
}
