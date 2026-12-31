package io.github.trysac.java_batch_inference_runner;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class BlankInputExceptionTest {
  @Test
  void hasCorrectCode() {
    BlankInputException ex = new BlankInputException();
    assertEquals("BLANK_INPUT", ex.getCode());
    assertEquals("Input is blank", ex.getMessage());
  }
}
