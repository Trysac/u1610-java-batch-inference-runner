package io.github.trysac.java_batch_inference_runner;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.LocalDate;

/**
 * Prices of one model, with the day and the place they were read from.
 *
 * @param inputUsdPerMillionTokens price of a million input tokens in US dollars
 * @param outputUsdPerMillionTokens price of a million output tokens in US dollars
 * @param date day on which the prices were valid
 * @param source where the prices come from
 */
public record PriceList(
    BigDecimal inputUsdPerMillionTokens,
    BigDecimal outputUsdPerMillionTokens,
    LocalDate date,
    String source) {
  private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);

  /**
   * Reads a price file: a JSON object with {@code input_usd_per_million_tokens}, {@code
   * output_usd_per_million_tokens}, {@code date} (YYYY-MM-DD) and {@code source}.
   *
   * @param file the price file
   * @return its prices
   * @throws BatchException if the file cannot be read or lacks any of the four values
   */
  public static PriceList load(Path file) {
    JsonNode json;
    try {
      json = Text.parseJson(Files.readString(file));
    } catch (IOException | BatchException e) {
      throw new BatchException("INVALID_PRICE", "The price file cannot be read: " + file, e);
    }
    JsonNode source = json.path("source");
    if (!source.isTextual() || source.asText().isBlank()) {
      throw new BatchException("INVALID_PRICE", "The price file needs 'source' as a text");
    }
    return new PriceList(
        price(json, "input_usd_per_million_tokens"),
        price(json, "output_usd_per_million_tokens"),
        date(json.path("date").asText()),
        source.asText());
  }

  private static BigDecimal price(JsonNode json, String name) {
    JsonNode value = json.path(name);
    if (!value.isNumber() || value.decimalValue().signum() < 0) {
      throw new BatchException(
          "INVALID_PRICE", "The price file needs '" + name + "' as a number, 0 or more");
    }
    return value.decimalValue();
  }

  private static LocalDate date(String text) {
    try {
      return LocalDate.parse(text);
    } catch (DateTimeException e) {
      throw new BatchException("INVALID_PRICE", "The price file needs 'date' as YYYY-MM-DD", e);
    }
  }

  /**
   * Calculates what a number of tokens cost.
   *
   * @param inputTokens tokens sent to the model
   * @param outputTokens tokens written by the model
   * @return the cost in US dollars, rounded to six decimals
   */
  public BigDecimal cost(long inputTokens, long outputTokens) {
    return inputUsdPerMillionTokens
        .multiply(BigDecimal.valueOf(inputTokens))
        .add(outputUsdPerMillionTokens.multiply(BigDecimal.valueOf(outputTokens)))
        .divide(MILLION, 6, RoundingMode.HALF_UP);
  }
}
