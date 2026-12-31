package io.github.trysac.java_batch_inference_runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class TextTest {
  @Test
  void parsesValidLine() {
    Text.InputRow row = Text.parseLine("{\"id\":\"1\",\"input\":\"hello\"}");
    assertEquals("1", row.id());
    assertEquals("hello", row.input());
  }

  @Test
  void rejectsBlank() {
    assertThrows(BlankInputException.class, () -> Text.parseLine(""));
  }

  @Test
  void rejectsMissingFields() {
    assertThrows(BatchException.class, () -> Text.parseLine("{\"id\":\"1\"}"));
  }

  @Test
  void rejectsInvalidJson() {
    assertThrows(BatchException.class, () -> Text.parseLine("not json"));
  }
}
