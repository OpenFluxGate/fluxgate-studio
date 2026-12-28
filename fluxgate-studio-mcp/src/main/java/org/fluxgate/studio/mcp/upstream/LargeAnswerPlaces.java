package org.fluxgate.studio.mcp.upstream;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * The places for large answers of the Admin API. They bound how much of the heap such answers fill
 * at the same time. A call first takes a place for the text of its answer and then one for the tree
 * that is parsed from it. The order is always the same and a call with both places waits for
 * nothing more, so two calls cannot block each other. The first call that waits gets the next
 * place.
 */
record LargeAnswerPlaces(Semaphore texts, Semaphore trees) {

  /**
   * The places for a heap of this size. All texts together may fill an eighth of it and all trees a
   * quarter. A tree takes about six bytes for every byte of its text, measured with captured
   * answers of all nine calls. One place of each kind is always there, however small the heap is.
   */
  static LargeAnswerPlaces forHeap(long heapBytes, int maxResponseBytes) {
    return new LargeAnswerPlaces(
        places(heapBytes / 8 / maxResponseBytes), places(heapBytes / 4 / 6 / maxResponseBytes));
  }

  private static Semaphore places(long number) {
    return new Semaphore(Math.clamp(number, 1, Integer.MAX_VALUE), true);
  }

  /** The places of one call. The call may take this long, and no wait goes on after that. */
  Held forCall(Duration timeLimit) {
    return new Held(System.nanoTime() + timeLimit.toNanos());
  }

  /** What one call holds. Closing it gives everything back. */
  final class Held implements AutoCloseable {

    private final long deadline;
    private final List<Semaphore> taken = new ArrayList<>(2);

    private Held(long deadline) {
      this.deadline = deadline;
    }

    /** Waits for a place for the text. False when none became free in time. */
    boolean takeText() {
      return take(texts);
    }

    /** Waits for a place for the tree. False when none became free in time. */
    boolean takeTree() {
      return take(trees);
    }

    private boolean take(Semaphore places) {
      boolean free = false;
      try {
        free = places.tryAcquire(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
      } catch (InterruptedException stopped) {
        Thread.currentThread().interrupt();
      }
      if (free) {
        taken.add(places);
      }
      return free;
    }

    @Override
    public void close() {
      taken.forEach(Semaphore::release);
    }
  }
}
