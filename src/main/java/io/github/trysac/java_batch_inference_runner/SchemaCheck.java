package io.github.trysac.java_batch_inference_runner;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks JSON values against a small part of JSON Schema: {@code type}, {@code required}, {@code
 * properties}, {@code items} and {@code enum}. A schema with any other keyword is refused, so that
 * no rule is ever ignored in silence.
 */
public final class SchemaCheck {
  private static final Set<String> KEYWORDS =
      Set.of("type", "required", "properties", "items", "enum");
  private static final Set<String> TYPES =
      Set.of("object", "array", "string", "number", "integer", "boolean", "null");

  private final String type;
  private final List<String> required;
  private final Map<String, SchemaCheck> properties;
  private final SchemaCheck items;
  private final List<JsonNode> allowed;

  private SchemaCheck(JsonNode schema, String at) {
    if (!schema.isObject()) {
      throw new SchemaException(at + ": a schema must be a JSON object");
    }
    for (Map.Entry<String, JsonNode> keyword : schema.properties()) {
      if (!KEYWORDS.contains(keyword.getKey())) {
        throw new SchemaException(at + ": unsupported keyword '" + keyword.getKey() + "'");
      }
    }
    this.type = readType(schema.get("type"), at);
    this.required = readRequired(schema.get("required"), at);
    this.properties = readProperties(schema.get("properties"), at);
    this.items = schema.has("items") ? new SchemaCheck(schema.get("items"), at + ".items") : null;
    this.allowed = readEnum(schema.get("enum"), at);
  }

  /**
   * Reads a schema.
   *
   * @param schema the schema as JSON
   * @return the check for that schema
   * @throws SchemaException if the schema is not valid or uses an unsupported keyword
   */
  public static SchemaCheck compile(JsonNode schema) {
    return new SchemaCheck(schema, "$");
  }

  /**
   * Checks one value.
   *
   * @param value the value to check
   * @return one reason for each mismatch, with its path; empty when the value matches
   */
  public List<String> check(JsonNode value) {
    List<String> reasons = new ArrayList<>();
    check(value, "$", reasons);
    return reasons;
  }

  private void check(JsonNode value, String at, List<String> reasons) {
    if (type != null && !hasType(value, type)) {
      reasons.add(at + ": expected type " + type + ", found " + typeOf(value));
      return;
    }
    if (allowed != null && allowed.stream().noneMatch(option -> same(option, value))) {
      reasons.add(at + ": the value is not in the enum");
    }
    if (value.isObject()) {
      for (String name : required) {
        if (!value.has(name)) {
          reasons.add(at + ": missing required property '" + name + "'");
        }
      }
      properties.forEach(
          (name, check) -> {
            if (value.has(name)) {
              check.check(value.get(name), at + "." + name, reasons);
            }
          });
    }
    if (value.isArray() && items != null) {
      for (int i = 0; i < value.size(); i++) {
        items.check(value.get(i), at + "[" + i + "]", reasons);
      }
    }
  }

  private static String readType(JsonNode node, String at) {
    if (node == null) {
      return null;
    }
    if (!node.isTextual() || !TYPES.contains(node.asText())) {
      throw new SchemaException(at + ": 'type' must be one of the JSON Schema type names");
    }
    return node.asText();
  }

  private static List<String> readRequired(JsonNode node, String at) {
    if (node == null) {
      return List.of();
    }
    List<String> names = new ArrayList<>();
    for (JsonNode name : node) {
      if (name.isTextual()) {
        names.add(name.asText());
      }
    }
    if (!node.isArray() || names.size() != node.size()) {
      throw new SchemaException(at + ": 'required' must be an array of strings");
    }
    return List.copyOf(names);
  }

  private static Map<String, SchemaCheck> readProperties(JsonNode node, String at) {
    if (node == null) {
      return Map.of();
    }
    if (!node.isObject()) {
      throw new SchemaException(at + ": 'properties' must be an object");
    }
    Map<String, SchemaCheck> checks = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> property : node.properties()) {
      checks.put(
          property.getKey(), new SchemaCheck(property.getValue(), at + "." + property.getKey()));
    }
    return Collections.unmodifiableMap(checks);
  }

  private static List<JsonNode> readEnum(JsonNode node, String at) {
    if (node == null) {
      return null;
    }
    if (!node.isArray() || node.isEmpty()) {
      throw new SchemaException(at + ": 'enum' must be an array with at least one value");
    }
    List<JsonNode> values = new ArrayList<>();
    node.forEach(values::add);
    return List.copyOf(values);
  }

  private static boolean hasType(JsonNode value, String type) {
    String found = typeOf(value);
    return found.equals(type) || ("number".equals(type) && "integer".equals(found));
  }

  /** Names the type as JSON Schema does: 1.0 is an integer. */
  private static String typeOf(JsonNode value) {
    return switch (value.getNodeType()) {
      case OBJECT -> "object";
      case ARRAY -> "array";
      case STRING -> "string";
      case BOOLEAN -> "boolean";
      case NUMBER -> value.decimalValue().stripTrailingZeros().scale() <= 0 ? "integer" : "number";
      default -> "null";
    };
  }

  /** Compares two values as JSON Schema does: numbers by value, whatever way they are written. */
  private static boolean same(JsonNode left, JsonNode right) {
    return left.equals(
        (a, b) -> {
          if (a.isNumber() && b.isNumber()) {
            return a.decimalValue().compareTo(b.decimalValue());
          }
          return a.equals(b) ? 0 : 1;
        },
        right);
  }
}
