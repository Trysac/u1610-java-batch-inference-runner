package io.github.trysac.java_batch_inference_runner;

/** Thrown when an input line has a blank id or a blank input. */
public class BlankInputException extends BatchException {
  private static final long serialVersionUID = 1L;

  /** Creates the failure with the code {@code BLANK_INPUT}. */
  public BlankInputException() {
    super("BLANK_INPUT", "Input is blank");
  }
}
