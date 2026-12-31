package io.github.trysac.java_batch_inference_runner;

import net.jqwik.api.ForAll;
import net.jqwik.api.Property;

class BatchRunnerPropertyTest {
  @Property
  void retryPolicyNeverReturnsNegativeDuration(
      @ForAll int status, @ForAll int attempt, @ForAll int maxAttempts) {
    var wait = RetryPolicy.decideRetry(status, attempt, maxAttempts, null);
    wait.ifPresent(d -> org.junit.jupiter.api.Assertions.assertTrue(!d.isNegative()));
  }
}
