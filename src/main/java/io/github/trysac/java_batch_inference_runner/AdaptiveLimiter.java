package io.github.trysac.java_batch_inference_runner;

import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Limits how many requests are in flight. The limit halves when the server is overloaded or slow
 * and grows by one after as many good answers in a row as the limit itself.
 */
public final class AdaptiveLimiter {
  private final int maxLimit;
  private final Lock lock = new ReentrantLock();
  private final Condition slotFree = lock.newCondition();
  private int currentLimit;
  private int inUse;
  private int successesInRow;

  /**
   * Creates a limiter.
   *
   * @param initialLimit requests allowed in flight at the start, at least 1
   * @param maxLimit highest limit it can grow to, at least {@code initialLimit}
   */
  public AdaptiveLimiter(int initialLimit, int maxLimit) {
    if (initialLimit < 1 || maxLimit < initialLimit) {
      throw new IllegalArgumentException("Requires 1 <= initialLimit <= maxLimit");
    }
    this.currentLimit = initialLimit;
    this.maxLimit = maxLimit;
  }

  /**
   * Takes a slot and waits while none is free.
   *
   * @throws InterruptedException if the thread is interrupted while it waits
   */
  public void acquire() throws InterruptedException {
    lock.lockInterruptibly();
    try {
      while (inUse >= currentLimit) {
        slotFree.await();
      }
      inUse++;
    } finally {
      lock.unlock();
    }
  }

  /** Gives a slot back. */
  public void release() {
    lock.lock();
    try {
      if (inUse == 0) {
        throw new IllegalStateException("release without acquire");
      }
      inUse--;
      slotFree.signalAll();
    } finally {
      lock.unlock();
    }
  }

  /** Halves the limit, down to 1, after an overload error or a slow answer. */
  public void onSlow() {
    lock.lock();
    try {
      currentLimit = Math.max(1, currentLimit / 2);
      successesInRow = 0;
    } finally {
      lock.unlock();
    }
  }

  /** Counts a good, fast answer; enough of them in a row raise the limit by one. */
  public void onSuccess() {
    lock.lock();
    try {
      successesInRow++;
      if (successesInRow >= currentLimit) {
        successesInRow = 0;
        if (currentLimit < maxLimit) {
          currentLimit++;
          slotFree.signalAll();
        }
      }
    } finally {
      lock.unlock();
    }
  }

  /**
   * Returns the limit in force now.
   *
   * @return requests allowed in flight
   */
  public int getCurrentLimit() {
    lock.lock();
    try {
      return currentLimit;
    } finally {
      lock.unlock();
    }
  }
}
