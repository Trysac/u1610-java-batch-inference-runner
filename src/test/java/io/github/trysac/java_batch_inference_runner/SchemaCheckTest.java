package io.github.trysac.java_batch_inference_runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class SchemaCheckTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  void compilesAndChecksObject() throws Exception {
    String schemaStr =
        "{\"type\": \"object\", \"required\": [\"name\"], \"properties\": {\"name\": {\"type\": \"string\"}}}";
    JsonNode schema = MAPPER.readTree(schemaStr);
    SchemaCheck check = SchemaCheck.compile(schema);
    String dataStr = "{\"name\": \"Alice\"}";
    JsonNode data = MAPPER.readTree(dataStr);
    assertTrue(check.check(data).isEmpty());
  }

  @Test
  void reportsMissingRequired() throws Exception {
    String schemaStr = "{\"type\": \"object\", \"required\": [\"name\"]}";
    JsonNode schema = MAPPER.readTree(schemaStr);
    SchemaCheck check = SchemaCheck.compile(schema);
    JsonNode data = MAPPER.readTree("{}");
    List<String> reasons = check.check(data);
    assertEquals(1, reasons.size());
    assertTrue(reasons.get(0).contains("missing required property 'name'"));
  }

  @Test
  void rejectsUnsupportedKeyword() throws Exception {
    String schemaStr = "{\"type\": \"string\", \"pattern\": \".*\"}";
    JsonNode schema = MAPPER.readTree(schemaStr);
    assertThrows(SchemaException.class, () -> SchemaCheck.compile(schema));
  }

  @Test
  void checksEnum() throws Exception {
    SchemaCheck check =
        SchemaCheck.compile(MAPPER.readTree("{\"type\": \"string\", \"enum\": [\"yes\", \"no\"]}"));
    assertTrue(check.check(MAPPER.readTree("\"yes\"")).isEmpty());
    assertEquals(1, check.check(MAPPER.readTree("\"maybe\"")).size());
  }

  @Test
  void checksArrays() throws Exception {
    String schemaStr = "{\"type\": \"array\", \"items\": {\"type\": \"integer\"}}";
    JsonNode schema = MAPPER.readTree(schemaStr);
    SchemaCheck check = SchemaCheck.compile(schema);
    JsonNode valid = MAPPER.readTree("[1,2,3]");
    assertTrue(check.check(valid).isEmpty());
    JsonNode invalid = MAPPER.readTree("[1,\"a\"]");
    List<String> reasons = check.check(invalid);
    assertEquals(1, reasons.size());
    assertTrue(reasons.get(0).contains("expected type integer"));
  }
}
