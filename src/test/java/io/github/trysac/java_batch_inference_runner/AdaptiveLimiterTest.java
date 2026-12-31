package io.github.trysac.java_batch_inference_runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AdaptiveLimiterTest {
  @Test
  void startsWithInitialLimit() {
    AdaptiveLimiter limiter = new AdaptiveLimiter(2, 4);
    assertEquals(2, limiter.getCurrentLimit());
  }

  @Test
  void onSlowHalvesLimit() {
    AdaptiveLimiter limiter = new AdaptiveLimiter(4, 8);
    limiter.onSlow();
    assertEquals(2, limiter.getCurrentLimit());
    limiter.onSlow();
    assertEquals(1, limiter.getCurrentLimit());
    limiter.onSlow();
    assertEquals(1, limiter.getCurrentLimit());
  }

  @Test
  void onSuccessIncreasesAfterThreshold() {
    AdaptiveLimiter limiter = new AdaptiveLimiter(2, 4);
    limiter.onSuccess();
    assertEquals(2, limiter.getCurrentLimit());
    limiter.onSuccess();
    assertEquals(3, limiter.getCurrentLimit());
    limiter.onSuccess();
    assertEquals(3, limiter.getCurrentLimit());
    limiter.onSuccess();
    assertEquals(3, limiter.getCurrentLimit());
    limiter.onSuccess();
    assertEquals(4, limiter.getCurrentLimit());
    limiter.onSuccess();
    assertEquals(4, limiter.getCurrentLimit());
  }

  @Test
  void acquireRelease() throws InterruptedException {
    AdaptiveLimiter limiter = new AdaptiveLimiter(1, 1);
    limiter.acquire();
    // second acquire should block, so run in another thread and interrupt
    Thread t =
        new Thread(
            () -> {
              try {
                limiter.acquire();
              } catch (InterruptedException e) {
                // expected
              }
            });
    t.start();
    Thread.sleep(100);
    assertTrue(t.isAlive());
    limiter.release();
    t.join(1000);
    assertTrue(!t.isAlive());
  }
}
