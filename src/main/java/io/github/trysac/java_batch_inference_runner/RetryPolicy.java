package io.github.trysac.java_batch_inference_runner;

import java.time.Duration;
import java.util.Optional;

/** Decides whether a failed request is sent again and how long to wait before that. */
public final class RetryPolicy {
  /** Longest wait of the exponential backoff. */
  static final Duration MAX_BACKOFF = Duration.ofSeconds(60);

  /** Longest {@code Retry-After} that is waited for; a longer one ends the row. */
  static final Duration MAX_RETRY_AFTER = Duration.ofHours(1);

  private RetryPolicy() {}

  /**
   * Decides on one failed attempt. Only failures that may pass are retried: no answer from the
   * network, 408, 429 and 5xx. The wait is what the server asked for, or 1, 2, 4… seconds up to 60.
   *
   * @param statusCode HTTP status code, or 0 when there was no answer
   * @param attempt number of the attempt that failed, from 1
   * @param maxAttempts attempts allowed in total
   * @param retryAfter the server's {@code Retry-After}, or {@code null} when it sent none
   * @return the wait before the next attempt, or empty when the row must not be sent again
   */
  public static Optional<Duration> decideRetry(
      int statusCode, int attempt, int maxAttempts, Duration retryAfter) {
    boolean mayPass =
        statusCode == 0
            || statusCode == 408
            || statusCode == 429
            || (statusCode >= 500 && statusCode <= 599);
    if (!mayPass || attempt >= maxAttempts) {
      return Optional.empty();
    }
    if (retryAfter != null && !retryAfter.isNegative()) {
      return retryAfter.compareTo(MAX_RETRY_AFTER) > 0 ? Optional.empty() : Optional.of(retryAfter);
    }
    int doublings = Math.min(Math.max(attempt, 1) - 1, 6);
    Duration backoff = Duration.ofSeconds(1L << doublings);
    return Optional.of(backoff.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : backoff);
  }
}
