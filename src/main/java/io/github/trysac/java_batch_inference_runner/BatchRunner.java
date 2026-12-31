package io.github.trysac.java_batch_inference_runner;

import io.github.trysac.java_batch_inference_runner.ModelClient.Answer;
import io.github.trysac.java_batch_inference_runner.RunReport.Outcome;
import java.io.BufferedReader;
import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/** Sends every pending row of one input file, each on its own virtual thread. */
public final class BatchRunner {
  private static final String DEFAULT_KEY_VARIABLE = "OPENAI_API_KEY";

  private final RunConfig config;
  private final StateStore store;
  private final AdaptiveLimiter limiter;
  private final String apiKey;
  private final AtomicBoolean started = new AtomicBoolean();
  private final AtomicReference<Outcome> stopReason = new AtomicReference<>();
  private final AtomicReference<RuntimeException> failure = new AtomicReference<>();
  private final CountDownLatch stopping = new CountDownLatch(1);
  private final AtomicLong rowsFinished = new AtomicLong();

  /**
   * Creates a runner for one run. The API key is read from the environment here.
   *
   * @param config the settings
   * @param store the open state file; the caller closes it
   * @throws IllegalArgumentException if the configured key variable is not set
   */
  public BatchRunner(RunConfig config, StateStore store) {
    this(
        config,
        store,
        new AdaptiveLimiter(config.maxConcurrency(), config.maxConcurrency()),
        readApiKey(config.apiKeyEnv(), System::getenv));
  }

  BatchRunner(RunConfig config, StateStore store, AdaptiveLimiter limiter, String apiKey) {
    this.config = config;
    this.store = store;
    this.limiter = limiter;
    this.apiKey = apiKey;
  }

  /** Reads the key; a variable that was named must be set, the default one may be missing. */
  static String readApiKey(String variable, UnaryOperator<String> environment) {
    if (variable == null) {
      return environment.apply(DEFAULT_KEY_VARIABLE);
    }
    String key = environment.apply(variable);
    if (key == null || key.isBlank()) {
      throw new IllegalArgumentException("The environment variable " + variable + " is not set");
    }
    return key;
  }

  /**
   * Runs the batch until no row is left, someone calls {@link #stop()} or the token limit is
   * reached. Then it waits for the rows in flight and writes both files.
   *
   * @return the report
   * @throws BatchException if a file is not valid or the run cannot go on; the progress is kept
   */
  public RunReport run() {
    if (!started.compareAndSet(false, true)) {
      throw new IllegalStateException("A BatchRunner runs only once");
    }
    long begin = System.nanoTime();
    String schemaText = readSchema();
    SchemaCheck schema = schemaText.isEmpty() ? null : compile(schemaText);
    PriceList prices = config.pricePath() == null ? null : PriceList.load(config.pricePath());
    long tokensBefore;
    try (ModelClient client =
        new ModelClient(config.baseUrl(), config.model(), apiKey, config.requestTimeout())) {
      store.register(config.inputPath(), config.model(), schemaText, config.retryFailed());
      tokensBefore = store.totals().tokens();
      stopAtTokenLimit();
      try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
        sendPendingRows(client, schema, executor);
      }
    }
    store.writeFiles(config.outputPath(), config.errorsPath());
    if (failure.get() != null) {
      throw failure.get();
    }
    return report(Duration.ofNanos(System.nanoTime() - begin), tokensBefore, prices);
  }

  /** Asks for an orderly stop: no new request leaves and the rows in flight finish. */
  public void stop() {
    stop(Outcome.STOPPED);
  }

  private void stop(Outcome reason) {
    stopReason.compareAndSet(null, reason);
    stopping.countDown();
  }

  private void abort(RuntimeException cause) {
    failure.compareAndSet(null, cause);
    stop(Outcome.STOPPED);
  }

  private boolean isStopping() {
    return stopping.getCount() == 0;
  }

  private String readSchema() {
    if (config.schemaPath() == null) {
      return "";
    }
    try {
      return Files.readString(config.schemaPath());
    } catch (IOException e) {
      throw new BatchException(
          "INVALID_SCHEMA", "The schema file cannot be read: " + config.schemaPath(), e);
    }
  }

  private static SchemaCheck compile(String schemaText) {
    try {
      return SchemaCheck.compile(Text.parseJson(schemaText));
    } catch (SchemaException e) {
      throw e;
    } catch (BatchException e) {
      throw new BatchException("INVALID_SCHEMA", "The schema: " + e.getMessage(), e);
    }
  }

  /** Reads the input again, one line at a time, so that memory does not grow with the file. */
  private void sendPendingRows(ModelClient client, SchemaCheck schema, ExecutorService executor) {
    try (BufferedReader reader = Files.newBufferedReader(config.inputPath())) {
      long line = 0;
      for (String text = reader.readLine(); text != null; text = reader.readLine()) {
        line++;
        String id = store.pendingId(line);
        if (id == null) {
          continue;
        }
        Text.InputRow row = Text.parseLine(text);
        if (!row.id().equals(id)) {
          throw new BatchException("INPUT_CHANGED", "The input file changed during the run");
        }
        limiter.acquire();
        if (isStopping()) {
          limiter.release();
          return;
        }
        executor.execute(() -> finishRow(client, schema, row));
      }
    } catch (IOException e) {
      abort(new BatchException("INPUT_UNREADABLE", "The input file cannot be read again", e));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      stop();
    } catch (RuntimeException e) {
      abort(e);
    }
  }

  private void finishRow(ModelClient client, SchemaCheck schema, Text.InputRow row) {
    try {
      sendUntilSettled(client, schema, row);
    } catch (InterruptedException e) {
      store.markPending(row.id(), true);
      Thread.currentThread().interrupt();
      stop();
    } catch (RuntimeException e) {
      abort(e);
    } finally {
      limiter.release();
    }
  }

  private void sendUntilSettled(ModelClient client, SchemaCheck schema, Text.InputRow row)
      throws InterruptedException {
    for (int attempt = 1; !isStopping(); attempt++) {
      store.markSent(row.id());
      Failure problem = sendOnce(client, schema, row);
      if (problem == null) {
        return;
      }
      Optional<Duration> wait =
          RetryPolicy.decideRetry(
              problem.status(), attempt, config.maxAttempts(), problem.retryAfter());
      if (wait.isEmpty()) {
        store.markFailed(row.id(), problem.code(), problem.detail());
        rowsFinished.incrementAndGet();
        return;
      }
      store.markPending(row.id(), problem.maybeReached());
      if (stopping.await(wait.get().toMillis(), TimeUnit.MILLISECONDS)) {
        return;
      }
    }
  }

  /** An attempt without an answer that settles the row; status 0 means no answer at all. */
  private record Failure(
      int status, String code, String detail, Duration retryAfter, boolean maybeReached) {}

  /** Sends the row once; returns null when the row is settled. */
  private Failure sendOnce(ModelClient client, SchemaCheck schema, Text.InputRow row)
      throws InterruptedException {
    long begin = System.nanoTime();
    Answer answer;
    try {
      answer = client.send(row.input());
    } catch (ConnectException | HttpConnectTimeoutException e) {
      limiter.onSlow();
      return new Failure(0, "CONNECTION_FAILED", "no connection to the server", null, false);
    } catch (IOException e) {
      limiter.onSlow();
      return new Failure(0, "NO_ANSWER", "the request left but no whole answer came", null, true);
    }
    int status = answer.status();
    boolean slow = System.nanoTime() - begin > config.slowAfter().toNanos();
    if (slow || status == 408 || status == 429 || status >= 500) {
      limiter.onSlow();
    } else if (status < 300) {
      limiter.onSuccess();
    }
    if (status == 401) {
      store.markPending(row.id(), false);
      abort(new BatchException("KEY_REFUSED", "The server refused the API key (HTTP 401)"));
      return null;
    }
    if (status < 200 || status > 299) {
      return new Failure(
          status,
          "HTTP_" + status,
          "the server answered HTTP " + status,
          answer.retryAfter(),
          false);
    }
    settle(row, answer, schema);
    return null;
  }

  private void settle(Text.InputRow row, Answer answer, SchemaCheck schema) {
    if (answer.text() == null) {
      store.markFailed(
          row.id(), "INVALID_ANSWER", "the answer has no message text", answer.usage());
    } else {
      List<String> reasons = schema == null ? List.of() : mismatches(schema, answer.text());
      if (reasons.isEmpty()) {
        store.markDone(row.id(), answer.text(), answer.usage());
      } else {
        store.markFailed(row.id(), "SCHEMA_MISMATCH", String.join("; ", reasons), answer.usage());
      }
    }
    rowsFinished.incrementAndGet();
    if (config.maxTotalTokens() > 0 && !answer.usage().reported()) {
      abort(
          new BatchException(
              "NO_TOKEN_USAGE", "The token limit cannot be kept: the server reports no tokens"));
    }
    stopAtTokenLimit();
  }

  private static List<String> mismatches(SchemaCheck schema, String text) {
    try {
      return schema.check(Text.parseJson(text));
    } catch (BatchException e) {
      return List.of(e.getMessage());
    }
  }

  private void stopAtTokenLimit() {
    if (config.maxTotalTokens() > 0 && store.totals().tokens() >= config.maxTotalTokens()) {
      stop(Outcome.TOKEN_LIMIT);
    }
  }

  private RunReport report(Duration duration, long tokensBefore, PriceList prices) {
    StateStore.Counts counts = store.counts();
    StateStore.Totals totals = store.totals();
    return new RunReport(
        counts.pending() == 0 ? Outcome.COMPLETED : stopReason.get(),
        counts.total(),
        counts.done(),
        counts.failed(),
        counts.pending(),
        store.maybeSentTwice(),
        totals.inputTokens(),
        totals.outputTokens(),
        totals.answersWithoutUsage(),
        rowsFinished.get(),
        totals.tokens() - tokensBefore,
        duration,
        prices,
        store.errorCauses());
  }
}
