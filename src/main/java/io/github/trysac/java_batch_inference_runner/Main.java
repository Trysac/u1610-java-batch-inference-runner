package io.github.trysac.java_batch_inference_runner;

import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Command-line entry point. */
public final class Main {
  static final int EXIT_DONE = 0;
  static final int EXIT_ROWS_FAILED = 1;
  static final int EXIT_USAGE = 2;
  static final int EXIT_TOKEN_LIMIT = 3;
  static final int EXIT_FAILURE = 4;
  static final int EXIT_STOPPED = 5;

  private static final Set<String> OPTIONS =
      Set.of(
          "input",
          "output",
          "errors",
          "state",
          "base-url",
          "model",
          "max-concurrency",
          "max-attempts",
          "max-total-tokens",
          "schema",
          "price",
          "timeout",
          "slow-after",
          "api-key-env");
  private static final Set<String> CONFIGURATION_ERRORS =
      Set.of("INVALID_SCHEMA", "INVALID_PRICE", "INPUT_UNREADABLE");

  private static final String USAGE =
      """
      Usage: java -jar java-batch-inference-runner.jar run --input FILE --output FILE
               --errors FILE --state FILE --base-url URL --model NAME [options]

      Options:
        --max-concurrency N   highest number of requests in flight (5)
        --max-attempts N      attempts for each row in one run (3)
        --max-total-tokens N  stop sending after N tokens, over all runs (0: no limit)
        --timeout SECONDS     longest wait for one whole answer (60)
        --slow-after SECONDS  a slower answer lowers the concurrency (half the timeout)
        --schema FILE         JSON Schema that every answer must match
        --price FILE          price file for the cost in the report
        --api-key-env NAME    environment variable with the API key (OPENAI_API_KEY)
        --retry-failed        send again the rows that failed in an earlier run
        --help                show this text

      Exit codes: 0 all rows done, 1 some rows failed, 2 wrong usage or configuration,
      3 token limit reached, 4 the run could not go on, 5 stopped in order.
      """;

  private Main() {}

  /**
   * Runs the command and ends the process with its exit code.
   *
   * @param args the command line
   */
  public static void main(String[] args) {
    StopHook hook = new StopHook(Runtime.getRuntime()::halt);
    Runtime.getRuntime().addShutdownHook(new Thread(hook, "orderly-stop"));
    int code = EXIT_FAILURE;
    try {
      code = run(args, System.out, System.err, hook);
    } finally {
      System.out.flush();
      hook.finished(code);
    }
    System.exit(code);
  }

  static int run(String[] args, PrintStream out, PrintStream err, StopHook hook) {
    if (args.length == 1 && ("--help".equals(args[0]) || "-h".equals(args[0]))) {
      out.print(USAGE);
      return EXIT_DONE;
    }
    try {
      RunConfig config = parse(args);
      try (StateStore store = new StateStore(config.statePath())) {
        BatchRunner runner = new BatchRunner(config, store);
        hook.watch(runner);
        RunReport report = runner.run();
        out.print(report.toText());
        return exitCode(report);
      }
    } catch (IllegalArgumentException e) {
      err.println("Error: " + e.getMessage());
      err.println("Run with --help to see the options.");
      return EXIT_USAGE;
    } catch (BatchException e) {
      err.println("Error " + e.getCode() + ": " + e.getMessage());
      return CONFIGURATION_ERRORS.contains(e.getCode()) ? EXIT_USAGE : EXIT_FAILURE;
    }
  }

  private static int exitCode(RunReport report) {
    return switch (report.outcome()) {
      case STOPPED -> EXIT_STOPPED;
      case TOKEN_LIMIT -> EXIT_TOKEN_LIMIT;
      case COMPLETED -> report.failedRows() > 0 ? EXIT_ROWS_FAILED : EXIT_DONE;
    };
  }

  static RunConfig parse(String[] args) {
    if (args.length == 0 || !"run".equals(args[0])) {
      throw new IllegalArgumentException("The first argument must be 'run'");
    }
    Map<String, String> options = new HashMap<>();
    boolean retryFailed = false;
    Iterator<String> rest = List.of(args).subList(1, args.length).iterator();
    while (rest.hasNext()) {
      String argument = rest.next();
      if ("--retry-failed".equals(argument)) {
        retryFailed = true;
        continue;
      }
      String name = argument.startsWith("--") ? argument.substring(2) : "";
      if (!OPTIONS.contains(name)) {
        throw new IllegalArgumentException("Unknown argument: " + argument);
      }
      if (!rest.hasNext()) {
        throw new IllegalArgumentException("Missing value for --" + name);
      }
      if (options.put(name, rest.next()) != null) {
        throw new IllegalArgumentException("--" + name + " is given twice");
      }
    }
    return configure(options, retryFailed);
  }

  private static RunConfig configure(Map<String, String> options, boolean retryFailed) {
    RunConfig.Builder builder =
        RunConfig.builder(
                Path.of(required(options, "input")),
                Path.of(required(options, "output")),
                Path.of(required(options, "errors")),
                Path.of(required(options, "state")),
                required(options, "base-url"),
                required(options, "model"))
            .maxConcurrency(Math.toIntExact(number(options, "max-concurrency", 5, 10_000)))
            .maxAttempts(Math.toIntExact(number(options, "max-attempts", 3, 1_000)))
            .maxTotalTokens(number(options, "max-total-tokens", 0, Long.MAX_VALUE))
            .requestTimeout(Duration.ofSeconds(number(options, "timeout", 60, 86_400)))
            .schema(path(options, "schema"))
            .price(path(options, "price"))
            .apiKeyEnv(options.get("api-key-env"))
            .retryFailed(retryFailed);
    if (options.containsKey("slow-after")) {
      builder.slowAfter(Duration.ofSeconds(number(options, "slow-after", 0, 86_400)));
    }
    return builder.build();
  }

  private static String required(Map<String, String> options, String name) {
    String value = options.get(name);
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("Missing required option: --" + name);
    }
    return value;
  }

  private static Path path(Map<String, String> options, String name) {
    return options.containsKey(name) ? Path.of(required(options, name)) : null;
  }

  private static long number(Map<String, String> options, String name, long missing, long max) {
    String value = options.get(name);
    if (value == null) {
      return missing;
    }
    if (!value.matches("\\d{1,18}") || Long.parseLong(value) > max) {
      throw new IllegalArgumentException(
          "--" + name + " must be a whole number from 0 to " + max + ": " + value);
    }
    return Long.parseLong(value);
  }
}
