package io.github.trysac.java_batch_inference_runner;

import java.util.concurrent.CompletableFuture;
import java.util.function.IntConsumer;

/**
 * Turns a termination signal into an orderly stop. As a shutdown hook it stops the runner, waits
 * until the run has closed its files, and ends the process with the exit code of the run.
 */
final class StopHook implements Runnable {
  private final IntConsumer halt;
  private final CompletableFuture<Integer> exitCode = new CompletableFuture<>();
  private BatchRunner runner;
  private boolean triggered;

  StopHook(IntConsumer halt) {
    this.halt = halt;
  }

  /** Names the runner to stop; a signal that came earlier stops it at once. */
  synchronized void watch(BatchRunner started) {
    runner = started;
    if (triggered) {
      started.stop();
    }
  }

  /** Reports that the run ended and its files are closed. */
  void finished(int code) {
    exitCode.complete(code);
  }

  @Override
  public void run() {
    if (exitCode.isDone()) {
      return;
    }
    trigger();
    halt.accept(exitCode.join());
  }

  private synchronized void trigger() {
    triggered = true;
    if (runner != null) {
      runner.stop();
    }
  }
}
