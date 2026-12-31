package io.github.trysac.java_batch_inference_runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.trysac.java_batch_inference_runner.LocalModel.Reply;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelClientTest {
  private static ModelClient.Answer send(Reply reply) throws Exception {
    try (LocalModel model = new LocalModel((prompt, time) -> reply);
        ModelClient client =
            new ModelClient(model.url(), "test-model", null, Duration.ofSeconds(5))) {
      ModelClient.Answer answer = client.send("hello");
      assertEquals(List.of(), model.keys(), "no key, no Authorization header");
      return answer;
    }
  }

  @Test
  void sendsAndParsesSuccess() throws Exception {
    ModelClient.Answer answer = send(Reply.text("hi", 10, 5));
    assertEquals(200, answer.status());
    assertEquals("hi", answer.text());
    assertEquals(new ModelClient.Usage(10, 5, true), answer.usage());
  }

  @Test
  void handlesErrorAndRetryAfter() throws Exception {
    ModelClient.Answer answer = send(Reply.status(429, "2"));
    assertEquals(429, answer.status());
    assertEquals(Duration.ofSeconds(2), answer.retryAfter());
  }

  @Test
  void answersWithoutTextOrTokensAreNotErrorsOfTheClient() throws Exception {
    ModelClient.Answer answer = send(new Reply(200, "not json", null, 0));
    assertNull(answer.text());
    assertEquals(new ModelClient.Usage(0, 0, false), answer.usage());
  }

  @Test
  void waitsNoLongerThanTheTimeout() throws Exception {
    try (LocalModel model = new LocalModel((prompt, time) -> Reply.text("late").after(3_000));
        ModelClient client =
            new ModelClient(model.url(), "test-model", null, Duration.ofMillis(200))) {
      assertThrows(IOException.class, () -> client.send("hello"));
    }
  }
}
