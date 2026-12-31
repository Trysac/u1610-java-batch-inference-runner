package io.github.trysac.java_batch_inference_runner;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Progress of a batch in one SQLite file, used by one process at a time. Every change is on disk
 * when its method returns, so a killed process loses nothing that it had recorded.
 */
public final class StateStore implements AutoCloseable {
  private static final String CREATE_ROWS =
      """
      CREATE TABLE IF NOT EXISTS rows (
        id TEXT PRIMARY KEY,
        line INTEGER,
        fingerprint TEXT NOT NULL,
        status TEXT NOT NULL CHECK (status IN ('pending', 'sent', 'done', 'failed')),
        maybe_twice INTEGER NOT NULL DEFAULT 0,
        output TEXT,
        error TEXT,
        detail TEXT)
      """;
  private static final String CREATE_REJECTED =
      """
      CREATE TABLE IF NOT EXISTS rejected (
        line INTEGER PRIMARY KEY, id TEXT, error TEXT NOT NULL, detail TEXT NOT NULL)
      """;
  private static final String CREATE_TOTALS =
      """
      CREATE TABLE IF NOT EXISTS totals (
        one INTEGER PRIMARY KEY CHECK (one = 1),
        input_tokens INTEGER NOT NULL,
        output_tokens INTEGER NOT NULL,
        answers_without_usage INTEGER NOT NULL)
      """;

  private final Connection connection;
  private final Lock lock = new ReentrantLock();

  /**
   * Opens the state file and creates it, with its directory, when it does not exist.
   *
   * @param file the SQLite file
   * @throws BatchException if another run uses the file or it is not a state file
   */
  public StateStore(Path file) {
    Connection opened = null;
    try {
      createParent(file);
      opened = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
      try (Statement statement = opened.createStatement()) {
        statement.execute("PRAGMA locking_mode=EXCLUSIVE");
        statement.execute("PRAGMA journal_mode=WAL");
        statement.execute("PRAGMA synchronous=NORMAL");
        statement.execute("BEGIN EXCLUSIVE");
        statement.execute(CREATE_ROWS);
        statement.execute("CREATE UNIQUE INDEX IF NOT EXISTS rows_line ON rows (line)");
        statement.execute(CREATE_REJECTED);
        statement.execute(CREATE_TOTALS);
        statement.execute("INSERT OR IGNORE INTO totals VALUES (1, 0, 0, 0)");
        statement.execute("COMMIT");
      }
    } catch (SQLException | IOException e) {
      closeQuietly(opened, e);
      throw new BatchException(
          "STATE_UNAVAILABLE",
          "The state file cannot be opened; another run may be using it: " + file,
          e);
    }
    this.connection = opened;
  }

  /** Rows of the current input by state; {@code failed} counts the rejected lines too. */
  record Counts(long done, long failed, long pending) {
    long total() {
      return done + failed + pending;
    }
  }

  /** Tokens of every run on this file. */
  record Totals(long inputTokens, long outputTokens, long answersWithoutUsage) {
    long tokens() {
      return inputTokens + outputTokens;
    }
  }

  /**
   * Records the whole input before anything is sent. Finished rows keep their result unless the
   * model, the schema or the row changed; a row that was in flight when a process died goes back to
   * pending and is marked, because its request may have reached the server.
   */
  void register(Path input, String model, String schema, boolean retryFailed) {
    inTransaction(
        () -> {
          update("UPDATE rows SET line = NULL WHERE line IS NOT NULL");
          update("DELETE FROM rejected");
          try (BufferedReader reader = Files.newBufferedReader(input)) {
            long line = 0;
            for (String text = reader.readLine(); text != null; text = reader.readLine()) {
              line++;
              if (!text.isBlank()) {
                registerLine(line, text, model + '\0' + schema + '\0', retryFailed);
              }
            }
          } catch (IOException e) {
            throw new BatchException(
                "INPUT_UNREADABLE", "The input file cannot be read as UTF-8 text: " + input, e);
          }
          return null;
        });
  }

  private void registerLine(long line, String text, String context, boolean retryFailed)
      throws SQLException {
    Text.InputRow row;
    try {
      row = Text.parseLine(text);
    } catch (BatchException e) {
      reject(line, null, e.getCode(), e.getMessage());
      return;
    }
    String fingerprint = sha256(context + row.input());
    try (PreparedStatement find =
        connection.prepareStatement("SELECT line, fingerprint, status FROM rows WHERE id = ?")) {
      find.setString(1, row.id());
      try (ResultSet found = find.executeQuery()) {
        if (!found.next()) {
          update(
              "INSERT INTO rows (id, line, fingerprint, status) VALUES (?, ?, ?, 'pending')",
              row.id(),
              line,
              fingerprint);
          return;
        }
        long firstLine = found.getLong(1);
        if (!found.wasNull()) {
          reject(line, row.id(), "DUPLICATE_ID", "the id is already on line " + firstLine);
          return;
        }
        if (!fingerprint.equals(found.getString(2))) {
          update(
              "UPDATE rows SET line = ?, fingerprint = ?, status = 'pending', maybe_twice = 0,"
                  + " output = NULL, error = NULL, detail = NULL WHERE id = ?",
              line,
              fingerprint,
              row.id());
          return;
        }
        update("UPDATE rows SET line = ? WHERE id = ?", line, row.id());
        if ("sent".equals(found.getString(3))) {
          update("UPDATE rows SET status = 'pending', maybe_twice = 1 WHERE id = ?", row.id());
        } else if (retryFailed && "failed".equals(found.getString(3))) {
          update(
              "UPDATE rows SET status = 'pending',"
                  + " maybe_twice = max(maybe_twice, error = 'NO_ANSWER'),"
                  + " error = NULL, detail = NULL WHERE id = ?",
              row.id());
        }
      }
    }
  }

  private void reject(long line, String id, String error, String detail) throws SQLException {
    update("INSERT INTO rejected VALUES (?, ?, ?, ?)", line, id, error, detail);
  }

  /** Returns the id of the row on that line when it is still to be sent, or null. */
  String pendingId(long line) {
    return locked(
        () -> {
          try (PreparedStatement find =
              connection.prepareStatement(
                  "SELECT id FROM rows WHERE line = ? AND status = 'pending'")) {
            find.setLong(1, line);
            try (ResultSet found = find.executeQuery()) {
              return found.next() ? found.getString(1) : null;
            }
          }
        });
  }

  /** Records that a request for the row is about to leave. */
  void markSent(String id) {
    inTransaction(
        () -> {
          update("UPDATE rows SET status = 'sent' WHERE id = ?", id);
          return null;
        });
  }

  /** Puts a row back; {@code maybeReached} means that the server may have got its request. */
  void markPending(String id, boolean maybeReached) {
    inTransaction(
        () -> {
          update(
              "UPDATE rows SET status = 'pending', maybe_twice = max(maybe_twice, ?) WHERE id = ?",
              maybeReached ? 1 : 0,
              id);
          return null;
        });
  }

  /** Records a result together with its tokens. */
  void markDone(String id, String output, ModelClient.Usage usage) {
    inTransaction(
        () -> {
          update("UPDATE rows SET status = 'done', output = ? WHERE id = ?", output, id);
          addUsage(usage);
          return null;
        });
  }

  /** Records a failure without an answer from the model. */
  void markFailed(String id, String error, String detail) {
    inTransaction(
        () -> {
          fail(id, error, detail);
          return null;
        });
  }

  /** Records an answer that cannot be used, together with its tokens. */
  void markFailed(String id, String error, String detail, ModelClient.Usage usage) {
    inTransaction(
        () -> {
          fail(id, error, detail);
          addUsage(usage);
          return null;
        });
  }

  private void fail(String id, String error, String detail) throws SQLException {
    update(
        "UPDATE rows SET status = 'failed', error = ?, detail = ? WHERE id = ?", error, detail, id);
  }

  private void addUsage(ModelClient.Usage usage) throws SQLException {
    update(
        "UPDATE totals SET input_tokens = input_tokens + ?, output_tokens = output_tokens + ?,"
            + " answers_without_usage = answers_without_usage + ?",
        usage.inputTokens(),
        usage.outputTokens(),
        usage.reported() ? 0 : 1);
  }

  Counts counts() {
    return locked(
        () -> {
          try (Statement statement = connection.createStatement();
              ResultSet found =
                  statement.executeQuery(
                      "SELECT count(*) FILTER (WHERE status = 'done'),"
                          + " count(*) FILTER (WHERE status = 'failed')"
                          + " + (SELECT count(*) FROM rejected),"
                          + " count(*) FILTER (WHERE status IN ('pending', 'sent'))"
                          + " FROM rows WHERE line IS NOT NULL")) {
            found.next();
            return new Counts(found.getLong(1), found.getLong(2), found.getLong(3));
          }
        });
  }

  Totals totals() {
    return locked(
        () -> {
          try (Statement statement = connection.createStatement();
              ResultSet found =
                  statement.executeQuery(
                      "SELECT input_tokens, output_tokens, answers_without_usage FROM totals")) {
            found.next();
            return new Totals(found.getLong(1), found.getLong(2), found.getLong(3));
          }
        });
  }

  /** Lists the rows whose request may have reached the server more than once. */
  List<String> maybeSentTwice() {
    return locked(
        () -> {
          List<String> ids = new ArrayList<>();
          try (Statement statement = connection.createStatement();
              ResultSet found =
                  statement.executeQuery(
                      "SELECT id FROM rows WHERE line IS NOT NULL AND maybe_twice = 1"
                          + " ORDER BY line")) {
            while (found.next()) {
              ids.add(found.getString(1));
            }
          }
          return ids;
        });
  }

  /** Counts the failed rows by error code, the most frequent first. */
  Map<String, Long> errorCauses() {
    return locked(
        () -> {
          Map<String, Long> causes = new LinkedHashMap<>();
          try (Statement statement = connection.createStatement();
              ResultSet found =
                  statement.executeQuery(
                      "SELECT error, count(*) AS n FROM ("
                          + "SELECT error FROM rejected UNION ALL SELECT error FROM rows"
                          + " WHERE line IS NOT NULL AND status = 'failed')"
                          + " GROUP BY error ORDER BY n DESC, error")) {
            while (found.next()) {
              causes.put(found.getString(1), found.getLong(2));
            }
          }
          return causes;
        });
  }

  /** Writes both files in the order of the input; each one appears whole or not at all. */
  void writeFiles(Path output, Path errors) {
    locked(
        () -> {
          writeLines(
              output,
              "SELECT id, output FROM rows WHERE line IS NOT NULL AND status = 'done'"
                  + " ORDER BY line",
              (found, json) ->
                  json.put("id", found.getString(1)).put("output", found.getString(2)));
          writeLines(
              errors,
              "SELECT id, line, error, detail FROM rejected UNION ALL"
                  + " SELECT id, line, error, detail FROM rows"
                  + " WHERE line IS NOT NULL AND status = 'failed' ORDER BY line",
              (found, json) ->
                  json.put("id", found.getString(1))
                      .put("line", found.getLong(2))
                      .put("error", found.getString(3))
                      .put("detail", found.getString(4)));
          return null;
        });
  }

  @FunctionalInterface
  private interface RowWriter {
    void write(ResultSet found, ObjectNode json) throws SQLException;
  }

  private void writeLines(Path file, String query, RowWriter row) throws SQLException {
    Path partial = file.resolveSibling(file.getFileName() + ".tmp");
    try {
      createParent(file);
      try (Statement statement = connection.createStatement();
          ResultSet found = statement.executeQuery(query);
          BufferedWriter writer = Files.newBufferedWriter(partial)) {
        while (found.next()) {
          ObjectNode json = Text.mapper().createObjectNode();
          row.write(found, json);
          writer.write(json.toString());
          writer.write('\n');
        }
      }
      moveInto(partial, file);
    } catch (IOException e) {
      throw new BatchException("OUTPUT_UNWRITABLE", "The file cannot be written: " + file, e);
    }
  }

  private static void moveInto(Path partial, Path file) throws IOException {
    try {
      Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private static void createParent(Path file) throws IOException {
    Path parent = file.toAbsolutePath().getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
  }

  @FunctionalInterface
  private interface Work<T> {
    T run() throws SQLException;
  }

  private <T> T locked(Work<T> work) {
    lock.lock();
    try {
      return work.run();
    } catch (SQLException e) {
      throw new BatchException("STATE_FAILED", "The state file cannot be read or written", e);
    } finally {
      lock.unlock();
    }
  }

  private <T> T inTransaction(Work<T> work) {
    return locked(
        () -> {
          connection.setAutoCommit(false);
          try {
            T result = work.run();
            connection.commit();
            return result;
          } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
          } finally {
            connection.setAutoCommit(true);
          }
        });
  }

  private void update(String sql, Object... values) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      for (int i = 0; i < values.length; i++) {
        statement.setObject(i + 1, values[i]);
      }
      statement.executeUpdate();
    }
  }

  private static String sha256(String text) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every Java runtime has SHA-256", e);
    }
  }

  private static void closeQuietly(Connection connection, Exception failure) {
    if (connection != null) {
      try {
        connection.close();
      } catch (SQLException e) {
        failure.addSuppressed(e);
      }
    }
  }

  /** Closes the state file. */
  @Override
  public void close() {
    locked(
        () -> {
          connection.close();
          return null;
        });
  }
}
