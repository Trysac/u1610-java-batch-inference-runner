package io.github.trysac.java_batch_inference_runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class RetryPolicyTest {
  @Test
  void retriesOn429() {
    Optional<Duration> wait = RetryPolicy.decideRetry(429, 1, 3, null);
    assertTrue(wait.isPresent());
    assertEquals(Duration.ofSeconds(1), wait.get());
  }

  @Test
  void noRetryOn400() {
    Optional<Duration> wait = RetryPolicy.decideRetry(400, 1, 3, null);
    assertTrue(wait.isEmpty());
  }

  @Test
  void respectsRetryAfter() {
    Duration retryAfter = Duration.ofSeconds(5);
    Optional<Duration> wait = RetryPolicy.decideRetry(429, 1, 3, retryAfter);
    assertEquals(retryAfter, wait.get());
  }

  @Test
  void stopsAfterMaxAttempts() {
    Optional<Duration> wait = RetryPolicy.decideRetry(500, 3, 3, null);
    assertTrue(wait.isEmpty());
  }

  @Test
  void retriesOnNetworkError() {
    Optional<Duration> wait = RetryPolicy.decideRetry(0, 1, 3, null);
    assertTrue(wait.isPresent());
  }
}
