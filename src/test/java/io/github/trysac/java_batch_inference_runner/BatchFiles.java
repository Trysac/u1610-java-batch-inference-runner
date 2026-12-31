package io.github.trysac.java_batch_inference_runner;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/** The files of one batch inside a temporary directory. */
record BatchFiles(Path directory, Path input) {
  static BatchFiles withRows(Path directory, int rows) throws IOException {
    Path input = directory.resolve("input.jsonl");
    try (BufferedWriter writer = Files.newBufferedWriter(input)) {
      for (int i = 1; i <= rows; i++) {
        writer.write("{\"id\":\"r" + i + "\",\"input\":\"r" + i + "\"}\n");
      }
    }
    return new BatchFiles(directory, input);
  }

  static BatchFiles withLines(Path directory, String... lines) throws IOException {
    Path input = directory.resolve("input.jsonl");
    Files.write(input, List.of(lines));
    return new BatchFiles(directory, input);
  }

  /** The same input with other result files and another state. */
  BatchFiles in(Path other) {
    return new BatchFiles(other, input);
  }

  Path output() {
    return directory.resolve("results.jsonl");
  }

  Path errors() {
    return directory.resolve("errors.jsonl");
  }

  Path state() {
    return directory.resolve("state.db");
  }

  RunConfig.Builder config(LocalModel model) {
    return RunConfig.builder(input, output(), errors(), state(), model.url(), "test-model")
        .requestTimeout(Duration.ofSeconds(20));
  }

  List<String> arguments(LocalModel model) {
    return List.of(
        "run",
        "--input",
        input.toString(),
        "--output",
        output().toString(),
        "--errors",
        errors().toString(),
        "--state",
        state().toString(),
        "--base-url",
        model.url(),
        "--model",
        "test-model");
  }

  RunReport run(RunConfig config) {
    try (StateStore store = new StateStore(config.statePath())) {
      return new BatchRunner(config, store).run();
    }
  }
}
