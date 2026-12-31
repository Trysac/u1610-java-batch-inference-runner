package io.github.trysac.java_batch_inference_runner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Sends one prompt at a time to an OpenAI-compatible chat completions endpoint. */
final class ModelClient implements AutoCloseable {
  private static final Duration MAX_CONNECT_TIMEOUT = Duration.ofSeconds(10);

  private final HttpClient http;
  private final URI endpoint;
  private final String model;
  private final String apiKey;
  private final Duration timeout;

  /** Creates a client; {@code apiKey} is null or blank for a server that needs none. */
  ModelClient(String baseUrl, String model, String apiKey, Duration timeout) {
    this.endpoint = URI.create(baseUrl.replaceAll("/+$", "") + "/v1/chat/completions");
    this.model = model;
    this.apiKey = apiKey == null ? "" : apiKey.strip();
    if (!this.apiKey.chars().allMatch(c -> c > ' ' && c < 127)) {
      throw new IllegalArgumentException("The API key has characters that a header cannot carry");
    }
    this.timeout = timeout;
    this.http =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(
                timeout.compareTo(MAX_CONNECT_TIMEOUT) < 0 ? timeout : MAX_CONNECT_TIMEOUT)
            .build();
  }

  /**
   * One answer of the server. {@code text} is null when the answer has no usable text, and {@code
   * retryAfter} is null when the server did not ask for a wait.
   */
  record Answer(int status, String text, Usage usage, Duration retryAfter) {}

  /** Tokens of one answer; {@code reported} is false when the server did not say. */
  record Usage(long inputTokens, long outputTokens, boolean reported) {
    static final Usage NONE = new Usage(0, 0, false);

    long total() {
      return inputTokens + outputTokens;
    }
  }

  /** Sends one prompt and waits for the whole answer, at most the configured timeout. */
  Answer send(String prompt) throws IOException, InterruptedException {
    ObjectNode body = Text.mapper().createObjectNode().put("model", model);
    body.putArray("messages").addObject().put("role", "user").put("content", prompt);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(endpoint)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
    if (!apiKey.isEmpty()) {
      request.header("Authorization", "Bearer " + apiKey);
    }
    HttpResponse<String> response = exchange(request.build());
    Duration retryAfter =
        parseRetryAfter(response.headers().firstValue("Retry-After").orElse(null), Instant.now());
    int status = response.statusCode();
    if (status < 200 || status > 299) {
      return new Answer(status, null, Usage.NONE, retryAfter);
    }
    return readAnswer(status, response.body(), retryAfter);
  }

  /** The timeout of a request object ends at the headers, so the whole exchange is timed here. */
  private HttpResponse<String> exchange(HttpRequest request)
      throws IOException, InterruptedException {
    CompletableFuture<HttpResponse<String>> pending =
        http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    try {
      return pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      throw new HttpTimeoutException("no whole answer within " + timeout.toMillis() + " ms");
    } catch (ExecutionException e) {
      if (e.getCause() instanceof IOException failure) {
        throw failure;
      }
      throw new IOException("the request failed", e.getCause());
    } finally {
      pending.cancel(true);
    }
  }

  private static Answer readAnswer(int status, String body, Duration retryAfter) {
    JsonNode json;
    try {
      json = Text.parseJson(body);
    } catch (BatchException e) {
      return new Answer(status, null, Usage.NONE, retryAfter);
    }
    JsonNode content = json.path("choices").path(0).path("message").path("content");
    return new Answer(
        status, content.isTextual() ? content.asText() : null, readUsage(json), retryAfter);
  }

  private static Usage readUsage(JsonNode json) {
    JsonNode usage = json.path("usage");
    JsonNode input = usage.path("prompt_tokens");
    JsonNode output = usage.path("completion_tokens");
    if (isCount(input) && isCount(output)) {
      return new Usage(input.asLong(), output.asLong(), true);
    }
    JsonNode total = usage.path("total_tokens");
    return isCount(total) ? new Usage(0, total.asLong(), true) : Usage.NONE;
  }

  private static boolean isCount(JsonNode node) {
    return node.isIntegralNumber() && node.canConvertToInt() && node.asInt() >= 0;
  }

  /** Reads seconds or an HTTP date; anything else counts as absent. */
  static Duration parseRetryAfter(String value, Instant now) {
    if (value == null) {
      return null;
    }
    String text = value.strip();
    if (text.matches("\\d{1,18}")) {
      return Duration.ofSeconds(Long.parseLong(text));
    }
    try {
      Instant until = ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
      Duration wait = Duration.between(now, until);
      return wait.isNegative() ? Duration.ZERO : wait;
    } catch (DateTimeException e) {
      return null;
    }
  }

  @Override
  public void close() {
    http.shutdownNow();
  }
}
