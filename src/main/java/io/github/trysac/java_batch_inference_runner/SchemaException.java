package io.github.trysac.java_batch_inference_runner;

/** Thrown when a schema is not valid or uses a keyword that is not supported. */
public class SchemaException extends BatchException {
  private static final long serialVersionUID = 1L;

  /**
   * Creates the failure with the code {@code INVALID_SCHEMA}.
   *
   * @param message what is wrong with the schema and where
   */
  public SchemaException(String message) {
    super("INVALID_SCHEMA", message);
  }
}
