package io.github.trysac.java_batch_inference_runner;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Reads JSON text and the lines of the input file. */
final class Text {
  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  /** Some editors put it at the start of a UTF-8 file. */
  private static final String BYTE_ORDER_MARK = "\uFEFF";

  private Text() {}

  /** One row of the input file. */
  record InputRow(String id, String input) {}

  static ObjectMapper mapper() {
    return MAPPER;
  }

  /** Reads one JSON value; the exception carries the position but never the text itself. */
  static JsonNode parseJson(String text) {
    try {
      JsonNode node = MAPPER.readTree(text);
      if (node == null || node.isMissingNode()) {
        throw new BatchException("INVALID_JSON", "the text is empty");
      }
      return node;
    } catch (JsonProcessingException e) {
      String where = e.getLocation() == null ? "" : " at column " + e.getLocation().getColumnNr();
      throw new BatchException("INVALID_JSON", "the text is not valid JSON" + where);
    }
  }

  /** Reads one line: an object with an {@code id} (string or integer) and a string input. */
  static InputRow parseLine(String text) {
    String line = text.startsWith(BYTE_ORDER_MARK) ? text.substring(1) : text;
    if (line.isBlank()) {
      throw new BlankInputException();
    }
    JsonNode node = parseJson(line);
    JsonNode id = node.path("id");
    JsonNode input = node.path("input");
    if (!(id.isTextual() || id.isIntegralNumber()) || !input.isTextual()) {
      throw new BatchException(
          "INVALID_INPUT",
          "the line must be an object with 'id' (string or integer) and 'input' (string)");
    }
    if (id.asText().isBlank() || input.asText().isBlank()) {
      throw new BlankInputException();
    }
    return new InputRow(id.asText(), input.asText());
  }
}
