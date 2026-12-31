package io.github.trysac.java_batch_inference_runner;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What a run did and where the batch stands after it.
 *
 * @param outcome why the run ended
 * @param totalRows rows of the input file, blank lines left out
 * @param doneRows rows with a result
 * @param failedRows rows in the errors file, lines that could not be read included
 * @param pendingRows rows still to be sent
 * @param maybeSentTwice ids of the rows whose request may have reached the server more than once
 * @param inputTokens input tokens of every run on this state file
 * @param outputTokens output tokens of every run on this state file
 * @param answersWithoutUsage answers of every run in which the server gave no token count
 * @param rowsThisRun rows that this run finished, with a result or with an error
 * @param tokensThisRun tokens used by this run
 * @param duration how long this run took
 * @param prices prices for the cost, or {@code null} without a price file
 * @param errorCauses failed rows by error code, the most frequent first
 */
public record RunReport(
    Outcome outcome,
    long totalRows,
    long doneRows,
    long failedRows,
    long pendingRows,
    List<String> maybeSentTwice,
    long inputTokens,
    long outputTokens,
    long answersWithoutUsage,
    long rowsThisRun,
    long tokensThisRun,
    Duration duration,
    PriceList prices,
    Map<String, Long> errorCauses) {

  /** Why a run ended. */
  public enum Outcome {
    /** Every row has a result or an error. */
    COMPLETED,
    /** Someone asked for a stop while rows were left. */
    STOPPED,
    /** The limit of tokens was reached while rows were left. */
    TOKEN_LIMIT
  }

  /** Copies the list and the map, so that the report never changes. */
  public RunReport {
    maybeSentTwice = List.copyOf(maybeSentTwice);
    errorCauses = Collections.unmodifiableMap(new LinkedHashMap<>(errorCauses));
  }

  /**
   * Writes the report for a person.
   *
   * @return the report as lines of text
   */
  public String toText() {
    double seconds = Math.max(duration.toNanos() / 1e9, 1e-9);
    StringBuilder text = new StringBuilder("Batch run report\n");
    line(text, "Outcome: %s", outcome.name().toLowerCase(Locale.ROOT).replace('_', ' '));
    line(
        text,
        "Rows: %d total, %d done, %d failed, %d left",
        totalRows,
        doneRows,
        failedRows,
        pendingRows);
    line(text, "This run: %d rows in %.2f s", rowsThisRun, seconds);
    line(text, "Speed: %.2f rows/s, %.2f tokens/s", rowsThisRun / seconds, tokensThisRun / seconds);
    line(text, "Tokens of all runs: %d input, %d output", inputTokens, outputTokens);
    if (answersWithoutUsage > 0) {
      line(text, "Answers without a token count: %d (their cost is unknown)", answersWithoutUsage);
    }
    if (prices == null) {
      line(text, "Cost: not calculated, no price file");
    } else {
      line(
          text,
          "Cost of all runs: %s USD (prices of %s, source: %s)",
          prices.cost(inputTokens, outputTokens).toPlainString(),
          prices.date(),
          prices.source());
    }
    line(text, "Maybe sent twice: %d", maybeSentTwice.size());
    maybeSentTwice.forEach(id -> line(text, "  %s", id));
    if (!errorCauses.isEmpty()) {
      line(text, "Error causes:");
      errorCauses.forEach((code, rows) -> line(text, "  %s: %d", code, rows));
    }
    return text.toString();
  }

  private static void line(StringBuilder text, String format, Object... values) {
    text.append(String.format(Locale.ROOT, format, values)).append('\n');
  }
}
