package io.github.trysac.java_batch_inference_runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StateStoreTest {
  private static final ModelClient.Usage USAGE = new ModelClient.Usage(3, 7, true);

  @TempDir Path directory;

  @Test
  void persistsRows() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 3);
    try (StateStore store = new StateStore(files.state())) {
      store.register(files.input(), "model", "", false);
      store.markSent("r1");
      store.markDone("r1", "answer", USAGE);
      store.markSent("r2");
    }
    try (StateStore store = new StateStore(files.state())) {
      store.register(files.input(), "model", "", false);

      assertNull(store.pendingId(1), "a finished row is not sent again");
      assertEquals("r2", store.pendingId(2));
      assertEquals(List.of("r2"), store.maybeSentTwice(), "r2 was in flight");
      assertEquals(new StateStore.Counts(1, 0, 2), store.counts());
      assertEquals(new StateStore.Totals(3, 7, 0), store.totals());
    }
  }

  @Test
  void anotherModelOrInputStartsTheRowAgain() throws Exception {
    BatchFiles files = BatchFiles.withRows(directory, 2);
    try (StateStore store = new StateStore(files.state())) {
      store.register(files.input(), "model", "", false);
      store.markDone("r1", "answer", USAGE);
      store.markDone("r2", "answer", USAGE);
      Files.writeString(
          files.input(), "{\"id\":\"r1\",\"input\":\"new\"}\n{\"id\":\"r2\",\"input\":\"r2\"}\n");
      store.register(files.input(), "model", "", false);
      assertEquals("r1", store.pendingId(1));
      assertNull(store.pendingId(2));

      store.register(files.input(), "other model", "", false);
      assertEquals("r2", store.pendingId(2));
    }
  }

  @Test
  void rejectsLinesThatCannotBeSent() throws Exception {
    BatchFiles files =
        BatchFiles.withLines(
            directory,
            "\uFEFF{\"id\":1,\"input\":\"a\"}",
            "not json",
            "",
            "{\"id\":\"1\",\"input\":\"b\"}",
            "{\"id\":\"x\"}",
            "{\"id\":\"y\",\"input\":\" \"}");
    try (StateStore store = new StateStore(files.state())) {
      store.register(files.input(), "model", "", false);

      assertEquals("1", store.pendingId(1));
      assertEquals(
          Map.of("INVALID_JSON", 1L, "DUPLICATE_ID", 1L, "INVALID_INPUT", 1L, "BLANK_INPUT", 1L),
          store.errorCauses());
    }
  }

  @Test
  void twoRunsCannotShareTheFile() {
    Path state = directory.resolve("state.db");
    try (StateStore first = new StateStore(state)) {
      BatchException refused = assertThrows(BatchException.class, () -> new StateStore(state));
      assertEquals("STATE_UNAVAILABLE", refused.getCode());
      assertEquals(0, first.counts().total());
    }
  }
}
