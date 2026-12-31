package io.github.trysac.java_batch_inference_runner;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** Starts the packaged command as a process of its own. */
record JavaProcess(Process process, Path out, Path err) {
  private static Path jar;

  /** Packages the current sources once and returns the single JAR. */
  static synchronized Path jar() throws IOException, InterruptedException {
    if (jar == null) {
      Path build = Files.createTempDirectory("batch-runner-jar");
      Path log = build.resolve("maven.log");
      ProcessBuilder maven =
          new ProcessBuilder(maven().toString(), "-B", "-q", "package", "-Dmaven.test.skip=true")
              .redirectErrorStream(true)
              .redirectOutput(log.toFile());
      maven.environment().put("FABRICA_BUILD_DIR", build.resolve("target").toString());
      Process process = maven.start();
      if (!process.waitFor(3, TimeUnit.MINUTES) || process.exitValue() != 0) {
        process.destroyForcibly();
        throw new IllegalStateException("The package was not built:\n" + Files.readString(log));
      }
      try (Stream<Path> files = Files.walk(build)) {
        jar =
            files
                .filter(file -> file.endsWith("java-batch-inference-runner.jar"))
                .findFirst()
                .orElseThrow();
      }
    }
    return jar;
  }

  private static Path maven() {
    boolean windows = System.getProperty("os.name").startsWith("Windows");
    String name = windows ? "mvn.cmd" : "mvn";
    return Stream.of(System.getenv("PATH").split(File.pathSeparator))
        .filter(directory -> !directory.isBlank())
        .map(directory -> Path.of(directory, name))
        .filter(Files::isRegularFile)
        .findFirst()
        .orElseThrow(() -> new IllegalStateException(name + " is not on the PATH"));
  }

  static JavaProcess start(Path directory, String key, List<String> arguments) throws IOException {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.addAll(arguments);
    Path out = Files.createTempFile(directory, "stdout", ".txt");
    Path err = Files.createTempFile(directory, "stderr", ".txt");
    ProcessBuilder builder =
        new ProcessBuilder(command).redirectOutput(out.toFile()).redirectError(err.toFile());
    builder.environment().remove("OPENAI_API_KEY");
    if (key != null) {
      builder.environment().put("OPENAI_API_KEY", key);
    }
    return new JavaProcess(builder.start(), out, err);
  }

  int waitForExit() throws InterruptedException {
    if (!process.waitFor(2, TimeUnit.MINUTES)) {
      process.destroyForcibly();
      throw new IllegalStateException("The process did not end");
    }
    return process.exitValue();
  }

  void kill() throws InterruptedException {
    process.destroyForcibly().waitFor();
  }

  String output() throws IOException {
    return Files.readString(out, StandardCharsets.UTF_8);
  }

  String errors() throws IOException {
    return Files.readString(err, StandardCharsets.UTF_8);
  }
}
