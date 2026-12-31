package io.github.trysac.java_batch_inference_runner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** An OpenAI-compatible HTTP server on 127.0.0.1 that answers as each test says. */
final class LocalModel implements AutoCloseable {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** What the server sends back; a null body closes the connection without an answer. */
  record Reply(int status, String body, String retryAfter, long delayMillis) {
    static Reply text(String content) {
      return text(content, 3, 7);
    }

    static Reply text(String content, int inputTokens, int outputTokens) {
      ObjectNode json = MAPPER.createObjectNode();
      json.putArray("choices").addObject().putObject("message").put("content", content);
      json.putObject("usage")
          .put("prompt_tokens", inputTokens)
          .put("completion_tokens", outputTokens);
      return new Reply(200, json.toString(), null, 0);
    }

    static Reply status(int status, String retryAfter) {
      return new Reply(status, "{}", retryAfter, 0);
    }

    static Reply hangUp() {
      return new Reply(0, null, null, 0);
    }

    Reply after(long millis) {
      return new Reply(status, body, retryAfter, millis);
    }
  }

  @FunctionalInterface
  interface Script {
    /** Answers the prompt; {@code time} is 1 for its first request. */
    Reply answer(String prompt, int time) throws InterruptedException;
  }

  private final HttpServer server;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
  private final Script script;
  private final Map<String, Integer> requests = new ConcurrentHashMap<>();
  private final List<String> keys = new CopyOnWriteArrayList<>();
  private final AtomicInteger total = new AtomicInteger();
  private final AtomicInteger inFlight = new AtomicInteger();
  private final AtomicInteger highest = new AtomicInteger();

  LocalModel(Script script) throws IOException {
    this.script = script;
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.setExecutor(executor);
    server.createContext("/v1/chat/completions", this::handle);
    server.start();
  }

  private void handle(HttpExchange exchange) throws IOException {
    highest.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
    try (exchange) {
      JsonNode body = MAPPER.readTree(exchange.getRequestBody());
      String prompt = body.path("messages").path(0).path("content").asText();
      total.incrementAndGet();
      String key = exchange.getRequestHeaders().getFirst("Authorization");
      if (key != null && keys.isEmpty()) {
        keys.add(key);
      }
      Reply reply = script.answer(prompt, requests.merge(prompt, 1, Integer::sum));
      Thread.sleep(reply.delayMillis());
      if (reply.body() == null) {
        return;
      }
      if (reply.retryAfter() != null) {
        exchange.getResponseHeaders().set("Retry-After", reply.retryAfter());
      }
      byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(reply.status(), bytes.length);
      exchange.getResponseBody().write(bytes);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      inFlight.decrementAndGet();
    }
  }

  String url() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  /** Requests received for each prompt. */
  Map<String, Integer> requests() {
    return requests;
  }

  int total() {
    return total.get();
  }

  int highestInFlight() {
    return highest.get();
  }

  /** The Authorization header of the first request that had one. */
  List<String> keys() {
    return keys;
  }

  void waitForRequests(int count) throws InterruptedException {
    long limit = System.nanoTime() + 60_000_000_000L;
    while (total.get() < count) {
      if (System.nanoTime() > limit) {
        throw new AssertionError("only " + total.get() + " of " + count + " requests arrived");
      }
      Thread.sleep(2);
    }
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }
}
