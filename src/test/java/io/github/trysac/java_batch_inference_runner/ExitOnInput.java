package io.github.trysac.java_batch_inference_runner;

import java.io.IOException;

/** Runs {@link Main} and ends the process in the usual way when standard input ends. */
final class ExitOnInput {
  private ExitOnInput() {}

  public static void main(String[] args) {
    Thread waiter =
        new Thread(
            () -> {
              try {
                while (System.in.read() >= 0) {
                  // Wait for the end of the input.
                }
              } catch (IOException e) {
                System.err.println("standard input failed: " + e.getMessage());
              }
              System.exit(99);
            });
    waiter.setDaemon(true);
    waiter.start();
    Main.main(args);
  }
}
