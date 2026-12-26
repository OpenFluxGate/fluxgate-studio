package org.fluxgate.studio.mcp.security;

import java.util.concurrent.Semaphore;

/**
 * The room that all request bodies share. A dense body needs up to two hundred times its size in
 * heap while it is parsed and checked, so many large bodies at the same time would exhaust the heap
 * although each of them is inside its own limit. The first block of every body is free, which is
 * enough for every ordinary message. Every further block comes out of a common stock.
 */
final class BodyStock {

  private static final int BLOCK_BYTES = 4096;
  private static final int BLOCKS = 200;

  private final Semaphore blocks;

  /** The stock is never smaller than one body of the largest allowed size needs. */
  BodyStock(long largestBody) {
    this.blocks = new Semaphore(Math.max(BLOCKS, blocksFor(largestBody)));
  }

  private static int blocksFor(long bytes) {
    return (int) (Math.max(bytes - 1, 0) / BLOCK_BYTES);
  }

  Share share() {
    return new Share();
  }

  /** What one request has taken out of the stock. It belongs to the thread of the request. */
  final class Share {

    private int taken;

    /** Takes the blocks that a body of this size still needs. False when they are not there. */
    boolean growTo(long bytes) {
      int missing = blocksFor(bytes) - taken;
      if (missing <= 0) {
        return true;
      }
      if (!blocks.tryAcquire(missing)) {
        return false;
      }
      taken += missing;
      return true;
    }

    void giveBack() {
      blocks.release(taken);
      taken = 0;
    }
  }
}
