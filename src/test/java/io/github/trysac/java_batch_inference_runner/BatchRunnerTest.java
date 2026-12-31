package io.github.trysac.java_batch_inference_runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.trysac.java_batch_inference_runner.LocalModel.Reply;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BatchRunnerTest {
  @TempDir Path directory;

  private static Path fixture(String name) throws URISyntaxException {
    return Path.of(BatchRunnerTest.class.getResource("/fixtures/" + name).toURI());
  }

  private static Reply answer(String prompt, int time) {
    return Reply.text("answer " + prompt);
  }

  @Test
  void writesResultsAndErrorsToSeparateFiles() throws Exception {
    BatchFiles files =
        BatchFiles.withLines(
            directory,
            "{\"id\":\"a\",\"input\":\"good\"}",
            "{\"id\":\"b\",\"input\":\"refused\"}",
            "broken",
            "{\"id\":\"c\",\"input\":\"also good\"}");
    try (LocalModel model =
        new LocalModel(
            (prompt, time) ->
                prompt.equals("refused") ? Reply.status(400, null) : answer(prompt, time))) {
      files.run(files.config(model).build());
    }
    assertEquals(
        """
        {"id":"a","output":"answer good"}
        {"id":"c","output":"answer also good"}
        """,
        Files.readString(files.output()));
    List<String> errors = Files.readAllLines(files.errors());
    assertEquals(2, errors.size());
    assertEquals(
        "{\"id\":\"b\",\"line\":2,\"error\":\"HTTP_400\",\"detail\":\"the server answered HTTP 400\"}",
        errors.get(0));
    assertTrue(errors.get(1).startsWith("{\"id\":null,\"line\":3,\"error\":\"INVALID_JSON\""));
  }

  @Test
  void newRunResumesWhereTheLastStopped() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 30);
    try (LocalModel model = new LocalModel((prompt, time) -> answer(prompt, time).after(20))) {
      RunConfig config = files.config(model).maxConcurrency(3).build();
      try (StateStore store = new StateStore(config.statePath())) {
        BatchRunner runner = new BatchRunner(config, store);
        Thread stopper =
            Thread.startVirtualThread(
                () -> {
                  try {
                    model.waitForRequests(9);
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  }
                  runner.stop();
                });
        RunReport first = runner.run();
        stopper.join();
        assertEquals(RunReport.Outcome.STOPPED, first.outcome());
        assertEquals(model.total(), first.doneRows());
        assertTrue(first.toText().contains("left"));
      }

      RunReport second = files.run(config);

      assertEquals(RunReport.Outcome.COMPLETED, second.outcome());
      assertEquals(30, second.doneRows());
      assertEquals(Set.of(1), Set.copyOf(model.requests().values()), "no row was sent twice");
      assertEquals(30, Files.readAllLines(files.output()).size());

      files.run(config);
      assertEquals(30, model.total(), "a finished batch sends nothing");
    }
  }

  @Test
  void concurrencyAdaptsToRateLimits() throws Exception {
    AdaptiveLimiter limiter = new AdaptiveLimiter(8, 8);
    List<Integer> limits = new CopyOnWriteArrayList<>();
    BatchFiles files = BatchFiles.withRows(directory, 300);
    AtomicInteger received = new AtomicInteger();
    try (LocalModel model =
        new LocalModel(
            (prompt, time) -> {
              limits.add(limiter.getCurrentLimit());
              int number = received.incrementAndGet();
              return number > 40 && number <= 60
                  ? Reply.status(429, "0")
                  : answer(prompt, time).after(2);
            })) {
      RunConfig config = files.config(model).maxConcurrency(8).maxAttempts(30).build();
      try (StateStore store = new StateStore(config.statePath())) {
        RunReport report = new BatchRunner(config, store, limiter, null).run();
        assertEquals(300, report.doneRows());
      }
      assertTrue(model.highestInFlight() > 1 && model.highestInFlight() <= 8);
    }
    assertFallsAndRecovers(limits);
  }

  @Test
  void concurrencyAdaptsToSlowAnswers() throws Exception {
    AdaptiveLimiter limiter = new AdaptiveLimiter(8, 8);
    List<Integer> limits = new CopyOnWriteArrayList<>();
    BatchFiles files = BatchFiles.withRows(directory, 200);
    AtomicInteger received = new AtomicInteger();
    try (LocalModel model =
        new LocalModel(
            (prompt, time) -> {
              limits.add(limiter.getCurrentLimit());
              int number = received.incrementAndGet();
              return answer(prompt, time).after(number > 20 && number <= 30 ? 900 : 1);
            })) {
      RunConfig config =
          files.config(model).maxConcurrency(8).slowAfter(Duration.ofMillis(600)).build();
      try (StateStore store = new StateStore(config.statePath())) {
        new BatchRunner(config, store, limiter, null).run();
      }
    }
    assertFallsAndRecovers(limits);
  }

  private static void assertFallsAndRecovers(List<Integer> limits) {
    int lowest = limits.stream().mapToInt(Integer::intValue).min().orElseThrow();
    int after =
        limits.subList(limits.indexOf(lowest), limits.size()).stream()
            .mapToInt(Integer::intValue)
            .max()
            .orElseThrow();
    assertEquals(8, limits.get(0));
    assertTrue(lowest <= 4, "the limit fell only to " + lowest);
    assertTrue(after > lowest, "the limit stayed at " + lowest);
  }

  @Test
  void retriesByKindOfError() throws Exception {
    BatchFiles files =
        BatchFiles.withLines(
            directory,
            "{\"id\":\"1\",\"input\":\"busy once\"}",
            "{\"id\":\"2\",\"input\":\"always down\"}",
            "{\"id\":\"3\",\"input\":\"bad request\"}",
            "{\"id\":\"4\",\"input\":\"cut once\"}");
    try (LocalModel model =
        new LocalModel(
            (prompt, time) ->
                switch (prompt) {
                  case "busy once" -> time == 1 ? Reply.status(429, "1") : answer(prompt, time);
                  case "always down" -> Reply.status(503, "0");
                  case "bad request" -> Reply.status(400, null);
                  default -> time == 1 ? Reply.hangUp() : answer(prompt, time);
                })) {
      long begin = System.nanoTime();
      RunReport report = files.run(files.config(model).maxAttempts(3).build());

      assertTrue(System.nanoTime() - begin >= 1_000_000_000L, "Retry-After was not respected");
      assertEquals(
          Map.of("busy once", 2, "always down", 3, "bad request", 1, "cut once", 2),
          model.requests());
      assertEquals(Map.of("HTTP_503", 1L, "HTTP_400", 1L), report.errorCauses());
      assertEquals(List.of("4"), report.maybeSentTwice());
    }
  }

  @Test
  void retryFailedSendsTheFailedRowsAgain() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 3);
    try (LocalModel model =
        new LocalModel(
            (prompt, time) ->
                prompt.equals("r2") && time == 1
                    ? Reply.status(400, null)
                    : answer(prompt, time))) {
      assertEquals(1, files.run(files.config(model).build()).failedRows());
      assertEquals(1, files.run(files.config(model).build()).failedRows());
      assertEquals(3, model.total());

      RunReport report = files.run(files.config(model).retryFailed(true).build());

      assertEquals(3, report.doneRows());
      assertEquals(4, model.total());
      assertEquals("", Files.readString(files.errors()));
    }
  }

  @Test
  void stopsAtTheTokenLimit() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 20);
    try (LocalModel model = new LocalModel(BatchRunnerTest::answer)) {
      RunConfig config = files.config(model).maxConcurrency(1).maxTotalTokens(45).build();
      RunReport report = files.run(config);

      assertEquals(RunReport.Outcome.TOKEN_LIMIT, report.outcome());
      assertEquals(5, model.total(), "5 answers of 10 tokens");
      files.run(config);
      assertEquals(5, model.total(), "the limit counts every run");
    }
  }

  @Test
  void checksEveryAnswerAgainstTheSchema() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 3);
    Path schema = directory.resolve("schema.json");
    Files.writeString(
        schema,
        "{\"type\":\"object\",\"required\":[\"label\"],\"properties\":{\"label\":{\"type\":\"string\"}}}");
    try (LocalModel model =
        new LocalModel(
            (prompt, time) ->
                switch (prompt) {
                  case "r1" -> Reply.text("{\"label\":\"ok\"}");
                  case "r2" -> Reply.text("{}");
                  default -> Reply.text("no json");
                })) {
      RunReport report = files.run(files.config(model).schema(schema).build());

      assertEquals(Map.of("SCHEMA_MISMATCH", 2L), report.errorCauses());
      List<String> errors = Files.readAllLines(files.errors());
      assertTrue(errors.get(0).contains("missing required property 'label'"), errors.get(0));
      assertTrue(errors.get(1).contains("not valid JSON"), errors.get(1));

      Files.writeString(schema, "{\"type\":\"string\",\"pattern\":\"a\"}");
      RunConfig config = files.config(model).schema(schema).build();
      BatchException refused = assertThrows(BatchException.class, () -> files.run(config));
      assertTrue(refused.getMessage().contains("pattern"), refused.getMessage());
      assertEquals(3, model.total(), "nothing was sent with a schema that is not supported");
    }
  }

  @Test
  void refusedKeyKeepsTheRowPending() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 5);
    AtomicReference<Reply> reply = new AtomicReference<>(Reply.status(401, null));
    try (LocalModel model = new LocalModel((prompt, time) -> reply.get())) {
      RunConfig config = files.config(model).maxConcurrency(1).build();
      BatchException refused = assertThrows(BatchException.class, () -> files.run(config));
      assertEquals("KEY_REFUSED", refused.getCode());
      assertEquals(1, model.total());

      reply.set(Reply.text("fine"));
      assertEquals(5, files.run(config).doneRows());
    }
  }

  @Test
  void keyComesOnlyFromTheEnvironment() {
    Map<String, String> environment = Map.of("OPENAI_API_KEY", "one", "OTHER", "two");
    assertEquals("one", BatchRunner.readApiKey(null, environment::get));
    assertEquals("two", BatchRunner.readApiKey("OTHER", environment::get));
    assertThrows(
        IllegalArgumentException.class, () -> BatchRunner.readApiKey("MISSING", environment::get));
  }

  @Test
  void reportShowsSpeedCostAndErrorCauses() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 4);
    try (LocalModel model =
        new LocalModel(
            (prompt, time) ->
                prompt.equals("r4")
                    ? Reply.status(400, null)
                    : Reply.text("x", 1_000_000, 500_000))) {
      String text = files.run(files.config(model).price(fixture("price.json")).build()).toText();

      assertTrue(text.contains("Rows: 4 total, 3 done, 1 failed, 0 left"), text);
      assertTrue(text.matches("(?s).*Speed: \\d[\\d.,]* rows/s, \\d[\\d.,]* tokens/s.*"), text);
      // 3 million input tokens at 0.50 USD and 1.5 million output tokens at 2.00 USD.
      assertTrue(text.matches("(?s).*Cost of all runs: 4\\.50* USD.*"), text);
      assertTrue(text.contains("prices of 2025-01-15, source: example price list"), text);
      assertTrue(text.contains("HTTP_400: 1"), text);

      String without = files.run(files.config(model).build()).toText();
      assertTrue(without.contains("Cost: not calculated, no price file"), without);
      assertFalse(without.contains("USD"), without);
    }
  }
}
