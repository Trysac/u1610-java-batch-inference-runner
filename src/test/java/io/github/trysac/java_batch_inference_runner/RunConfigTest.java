package io.github.trysac.java_batch_inference_runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class RunConfigTest {
  private static RunConfig.Builder config(String baseUrl) {
    return RunConfig.builder(
        Path.of("in"), Path.of("out"), Path.of("err"), Path.of("state"), baseUrl, "model");
  }

  @Test
  void validConfig() {
    RunConfig config =
        config("http://localhost").maxConcurrency(5).requestTimeout(Duration.ofSeconds(30)).build();
    assertEquals(5, config.maxConcurrency());
    assertEquals(Duration.ofSeconds(30), config.requestTimeout());
  }

  @Test
  void invalidConcurrency() {
    RunConfig.Builder config = config("http://localhost");
    assertThrows(IllegalArgumentException.class, () -> config.maxConcurrency(0).build());
  }

  @Test
  void blankBaseUrl() {
    RunConfig.Builder config = config(" ");
    assertThrows(IllegalArgumentException.class, config::build);
  }
}
