package io.github.trysac.java_batch_inference_runner;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable settings of a run.
 *
 * @param inputPath JSONL file with the rows, each with {@code id} and {@code input}
 * @param outputPath JSONL file for the results
 * @param errorsPath JSONL file for the rows that failed
 * @param statePath SQLite file that keeps the progress
 * @param baseUrl address of the server, without {@code /v1}
 * @param model name of the model
 * @param maxConcurrency highest number of requests in flight, at least 1
 * @param maxAttempts attempts for each row in one run, at least 1
 * @param maxTotalTokens tokens after which no more rows are sent, over all runs; 0 for no limit
 * @param schemaPath JSON Schema that every answer must match, or {@code null}
 * @param pricePath price file for the cost, or {@code null}
 * @param requestTimeout longest wait for one whole answer
 * @param slowAfter an answer slower than this lowers the concurrency
 * @param retryFailed whether rows that failed in an earlier run are sent again
 * @param apiKeyEnv environment variable with the API key, or {@code null} for {@code
 *     OPENAI_API_KEY} if it is set
 */
public record RunConfig(
    Path inputPath,
    Path outputPath,
    Path errorsPath,
    Path statePath,
    String baseUrl,
    String model,
    int maxConcurrency,
    int maxAttempts,
    long maxTotalTokens,
    Path schemaPath,
    Path pricePath,
    Duration requestTimeout,
    Duration slowAfter,
    boolean retryFailed,
    String apiKeyEnv) {

  private static final Duration LONGEST_TIMEOUT = Duration.ofDays(1);

  /** Checks every setting; the exception names the one that is wrong. */
  public RunConfig {
    Set<Path> files = new HashSet<>();
    for (Path file : List.of(inputPath, outputPath, errorsPath, statePath)) {
      files.add(file.toAbsolutePath().normalize());
    }
    require(files.size() == 4, "input, output, errors and state must be four different files");
    requireServer(baseUrl);
    require(!model.isBlank(), "model must not be blank");
    require(maxConcurrency >= 1, "maxConcurrency must be >= 1");
    require(maxAttempts >= 1, "maxAttempts must be >= 1");
    require(maxTotalTokens >= 0, "maxTotalTokens must be >= 0");
    require(
        requestTimeout.compareTo(Duration.ofMillis(1)) >= 0
            && requestTimeout.compareTo(LONGEST_TIMEOUT) <= 0,
        "requestTimeout must be between 1 ms and 1 day");
    require(slowAfter.isPositive(), "slowAfter must be positive");
    require(apiKeyEnv == null || !apiKeyEnv.isBlank(), "apiKeyEnv must not be blank");
  }

  /**
   * Starts a configuration with the settings that have no default.
   *
   * @param input JSONL file with the rows
   * @param output JSONL file for the results
   * @param errors JSONL file for the rows that failed
   * @param state SQLite file that keeps the progress
   * @param baseUrl address of the server, without {@code /v1}
   * @param model name of the model
   * @return a builder with the default of every other setting
   */
  public static Builder builder(
      Path input, Path output, Path errors, Path state, String baseUrl, String model) {
    return new Builder(input, output, errors, state, baseUrl, model);
  }

  private static void requireServer(String baseUrl) {
    URI uri = URI.create(baseUrl);
    require(
        ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
            && uri.getHost() != null,
        "baseUrl must be an http or https address");
    require(
        uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null,
        "baseUrl must not have a user, a query or a fragment");
  }

  private static void require(boolean condition, String message) {
    if (!condition) {
      throw new IllegalArgumentException(message);
    }
  }

  /** Collects the settings that have a default. */
  public static final class Builder {
    private final Path input;
    private final Path output;
    private final Path errors;
    private final Path state;
    private final String baseUrl;
    private final String model;
    private int maxConcurrency = 5;
    private int maxAttempts = 3;
    private long maxTotalTokens;
    private Path schema;
    private Path price;
    private Duration requestTimeout = Duration.ofSeconds(60);
    private Duration slowAfter;
    private boolean retryFailed;
    private String apiKeyEnv;

    private Builder(
        Path input, Path output, Path errors, Path state, String baseUrl, String model) {
      this.input = Objects.requireNonNull(input, "input");
      this.output = Objects.requireNonNull(output, "output");
      this.errors = Objects.requireNonNull(errors, "errors");
      this.state = Objects.requireNonNull(state, "state");
      this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl");
      this.model = Objects.requireNonNull(model, "model");
    }

    /**
     * Sets the highest number of requests in flight.
     *
     * @param value at least 1; the default is 5
     * @return this builder
     */
    public Builder maxConcurrency(int value) {
      this.maxConcurrency = value;
      return this;
    }

    /**
     * Sets the attempts for each row in one run.
     *
     * @param value at least 1; the default is 3
     * @return this builder
     */
    public Builder maxAttempts(int value) {
      this.maxAttempts = value;
      return this;
    }

    /**
     * Sets the tokens after which no more rows are sent, counted over all runs.
     *
     * @param value 0 for no limit, which is the default
     * @return this builder
     */
    public Builder maxTotalTokens(long value) {
      this.maxTotalTokens = value;
      return this;
    }

    /**
     * Sets the JSON Schema that every answer must match.
     *
     * @param value the schema file, or {@code null} for no check
     * @return this builder
     */
    public Builder schema(Path value) {
      this.schema = value;
      return this;
    }

    /**
     * Sets the price file for the cost in the report.
     *
     * @param value the price file, or {@code null} for no cost
     * @return this builder
     */
    public Builder price(Path value) {
      this.price = value;
      return this;
    }

    /**
     * Sets the longest wait for one whole answer.
     *
     * @param value from 1 ms to 1 day; the default is 60 seconds
     * @return this builder
     */
    public Builder requestTimeout(Duration value) {
      this.requestTimeout = value;
      return this;
    }

    /**
     * Sets how slow an answer must be to lower the concurrency.
     *
     * @param value a positive time; the default is half of the request timeout
     * @return this builder
     */
    public Builder slowAfter(Duration value) {
      this.slowAfter = value;
      return this;
    }

    /**
     * Sets whether rows that failed in an earlier run are sent again.
     *
     * @param value the default is {@code false}
     * @return this builder
     */
    public Builder retryFailed(boolean value) {
      this.retryFailed = value;
      return this;
    }

    /**
     * Sets the environment variable that holds the API key.
     *
     * @param value its name; the run is refused if it is not set
     * @return this builder
     */
    public Builder apiKeyEnv(String value) {
      this.apiKeyEnv = value;
      return this;
    }

    /**
     * Checks the settings and creates the configuration.
     *
     * @return the configuration
     * @throws IllegalArgumentException if a setting is wrong
     */
    public RunConfig build() {
      return new RunConfig(
          input,
          output,
          errors,
          state,
          baseUrl,
          model,
          maxConcurrency,
          maxAttempts,
          maxTotalTokens,
          schema,
          price,
          requestTimeout,
          slowAfter == null ? requestTimeout.dividedBy(2) : slowAfter,
          retryFailed,
          apiKeyEnv);
    }
  }
}
