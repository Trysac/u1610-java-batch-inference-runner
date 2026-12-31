package io.github.trysac.java_batch_inference_runner;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.trysac.java_batch_inference_runner.LocalModel.Reply;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs the packaged command as users do: one JAR in a process of its own. */
class ProcessTest {
  @TempDir Path directory;

  private static List<String> command(List<String> options, List<String> arguments)
      throws Exception {
    List<String> command = new ArrayList<>(options);
    command.addAll(List.of("-jar", JavaProcess.jar().toString()));
    command.addAll(arguments);
    return command;
  }

  @Test
  void runsFromSingleJar() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 2);
    try (LocalModel model = new LocalModel((prompt, time) -> Reply.text("answer " + prompt))) {
      JavaProcess run =
          JavaProcess.start(directory, "test-key", command(List.of(), files.arguments(model)));

      assertEquals(0, run.waitForExit(), run.errors());
      assertEquals(
          "{\"id\":\"r1\",\"output\":\"answer r1\"}\n{\"id\":\"r2\",\"output\":\"answer r2\"}\n",
          Files.readString(files.output()));
      assertEquals("", Files.readString(files.errors()));
      assertTrue(run.output().contains("Rows: 2 total, 2 done, 0 failed, 0 left"), run.output());
      assertEquals(Set.of("Bearer test-key"), Set.copyOf(model.keys()));
    }
  }

  @Test
  void killedRunsEndWithTheSameResult() throws Exception {
    LocalModel.Script script =
        (prompt, time) ->
            (prompt.endsWith("7") ? Reply.status(400, null) : Reply.text("answer " + prompt))
                .after(20);
    BatchFiles whole = BatchFiles.withRows(directory, 200);
    try (LocalModel model = new LocalModel(script)) {
      whole.run(whole.config(model).build());
    }

    BatchFiles killed = whole.in(Files.createDirectory(directory.resolve("killed")));
    long seed = System.nanoTime();
    Random random = new Random(seed);
    try (LocalModel model = new LocalModel(script)) {
      List<String> command = command(List.of(), killed.arguments(model));
      for (int kills = 0; kills < 5; kills++) {
        JavaProcess run = JavaProcess.start(directory, null, command);
        model.waitForRequests(model.total() + 1 + random.nextInt(25));
        Thread.sleep(random.nextInt(20));
        run.kill();
      }
      JavaProcess last = JavaProcess.start(directory, null, command);

      assertEquals(1, last.waitForExit(), last.errors());
      String message = "seed " + seed;
      assertArrayEquals(
          Files.readAllBytes(whole.output()), Files.readAllBytes(killed.output()), message);
      assertArrayEquals(
          Files.readAllBytes(whole.errors()), Files.readAllBytes(killed.errors()), message);
      Set<String> listed =
          last.output()
              .lines()
              .dropWhile(line -> !line.startsWith("Maybe sent twice: "))
              .skip(1)
              .takeWhile(line -> line.startsWith("  "))
              .map(String::strip)
              .collect(Collectors.toSet());
      Set<String> sentAgain =
          model.requests().entrySet().stream()
              .filter(entry -> entry.getValue() > 1)
              .map(entry -> entry.getKey())
              .collect(Collectors.toSet());
      assertTrue(listed.containsAll(sentAgain), message + ": " + sentAgain + " in " + listed);
      assertTrue(listed.size() <= 25, message + ": at most the rows in flight at 5 kills");
    }
  }

  @Test
  void orderlyStopSavesProgress() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 60);
    try (LocalModel model =
        new LocalModel((prompt, time) -> Reply.text("answer " + prompt).after(100))) {
      List<String> command = new ArrayList<>();
      command.add("-cp");
      command.add(
          JavaProcess.jar()
              + File.pathSeparator
              + Path.of(
                  ExitOnInput.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
      command.add(ExitOnInput.class.getName());
      command.addAll(files.arguments(model));
      JavaProcess run = JavaProcess.start(directory, null, command);
      model.waitForRequests(12);
      run.process().getOutputStream().close();

      assertEquals(5, run.waitForExit(), run.errors());
      assertTrue(run.output().contains("Outcome: stopped"), run.output());
      int sent = model.total();
      assertTrue(sent < 60, "the stop came before the end: " + sent);
      assertEquals(sent, Files.readAllLines(files.output()).size(), "rows in flight finished");

      RunReport second = files.run(files.config(model).build());

      assertEquals(60, second.doneRows());
      assertEquals(List.of(), second.maybeSentTwice());
      assertEquals(Set.of(1), Set.copyOf(model.requests().values()));
    }
  }

  @Test
  void tenThousandRowsFitInSmallHeap() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 10_000);
    try (LocalModel model = new LocalModel((prompt, time) -> Reply.text("answer " + prompt))) {
      JavaProcess run =
          JavaProcess.start(directory, null, command(List.of("-Xmx32m"), files.arguments(model)));

      assertEquals(0, run.waitForExit(), run.errors());
      try (Stream<String> lines = Files.lines(files.output())) {
        assertEquals(10_000, lines.count());
      }
      assertEquals(10_000, model.total());
    }
  }
}
