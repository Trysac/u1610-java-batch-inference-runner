package io.github.trysac.java_batch_inference_runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.trysac.java_batch_inference_runner.LocalModel.Reply;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {
  @TempDir Path directory;

  private record Result(int code, String out, String err) {}

  private static Result run(List<String> arguments) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    int code =
        Main.run(
            arguments.toArray(String[]::new),
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8),
            new StopHook(status -> {}));
    return new Result(
        code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  private static List<String> with(List<String> arguments, String... more) {
    List<String> all = new ArrayList<>(arguments);
    all.addAll(List.of(more));
    return all;
  }

  @Test
  void runsSuccessfully() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 2);
    try (LocalModel model = new LocalModel((prompt, time) -> Reply.text("fine"))) {
      Result result = run(files.arguments(model));
      assertEquals(0, result.code(), result.err());
      assertTrue(result.out().startsWith("Batch run report"), result.out());
    }
  }

  @Test
  void exitCodeTellsWhatHappened() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 6);
    try (LocalModel model =
        new LocalModel(
            (prompt, time) -> prompt.equals("r6") ? Reply.status(400, null) : Reply.text("fine"))) {
      List<String> arguments = files.arguments(model);
      List<String> limited = with(arguments, "--max-concurrency", "1", "--max-total-tokens", "20");
      assertEquals(3, run(limited).code(), "token limit");
      assertEquals(1, run(arguments).code(), "a row failed");
      try (StateStore other = new StateStore(files.state())) {
        assertEquals(6, other.counts().total());
        assertEquals(4, run(arguments).code(), "the state is in use");
      }
      Files.delete(files.input());
      assertEquals(2, run(arguments).code(), "no input file");
    }
  }

  @Test
  void explainsWrongArguments() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 1);
    try (LocalModel model = new LocalModel((prompt, time) -> Reply.text("fine"))) {
      List<String> good = files.arguments(model);
      assertUsageError(List.of(), "The first argument must be 'run'");
      assertUsageError(good.subList(0, good.size() - 2), "Missing required option: --model");
      assertUsageError(with(good, "--wrong"), "Unknown argument: --wrong");
      assertUsageError(with(good, "--schema"), "Missing value for --schema");
      assertUsageError(with(good, "--model", "x"), "--model is given twice");
      assertUsageError(with(good, "--max-attempts", "many"), "--max-attempts must be a whole");
      assertEquals(0, model.total());
    }
  }

  private static void assertUsageError(List<String> arguments, String message) {
    Result result = run(arguments);
    assertEquals(2, result.code());
    assertTrue(result.err().contains(message), result.err());
  }

  @Test
  void helpListsTheOptions() {
    Result result = run(List.of("--help"));
    assertEquals(0, result.code());
    assertTrue(result.out().contains("--retry-failed"), result.out());
  }
}
