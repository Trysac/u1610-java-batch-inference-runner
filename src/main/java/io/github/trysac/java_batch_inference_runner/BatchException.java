package io.github.trysac.java_batch_inference_runner;

/** Failure of a batch run, with a stable code for programs that handle it. */
public class BatchException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  /** Stable, upper-case code of the failure. */
  private final String code;

  /**
   * Creates a failure without a cause.
   *
   * @param code stable, upper-case code of the failure
   * @param message what went wrong, for a person
   */
  public BatchException(String code, String message) {
    super(message);
    this.code = code;
  }

  /**
   * Creates a failure with its cause.
   *
   * @param code stable, upper-case code of the failure
   * @param message what went wrong, for a person
   * @param cause the exception behind the failure
   */
  public BatchException(String code, String message, Throwable cause) {
    super(message, cause);
    this.code = code;
  }

  /**
   * Returns the stable code of the failure.
   *
   * @return the code, for example {@code INVALID_INPUT}
   */
  public String getCode() {
    return code;
  }
}
