# Java Batch Inference Runner

Runs a large JSON Lines file through an OpenAI-compatible chat-completions model and resumes where it stopped, without paying twice for a finished row.

## Features

- Progress of every row in one SQLite file. A stopped or killed run resumes from the recorded state; a row that was in flight when a process died goes back to pending and is listed as maybe sent twice.
- Concurrency that halves on HTTP 408, 429, 5xx, connection errors or slow answers, and grows by one after as many good fast answers as the current limit, up to `--max-concurrency`.
- Retries for no answer, 408, 429 and 5xx, using `Retry-After` or exponential backoff, with limits on attempts and total tokens.
- Optional check of every answer against a JSON Schema subset: `type`, `required`, `properties`, `items` and `enum`.
- Report with speed, token totals, cost from a price file, rows that may have been sent twice, and error causes.
- One JAR for Java 21, with no framework.

Security notes: [docs/SECURITY.md](docs/SECURITY.md).

## Installation

The package is not published to a Maven registry; build it from the repository. You need JDK 21 and Maven.

```bash
git clone https://github.com/Trysac/u1610-java-batch-inference-runner.git
cd u1610-java-batch-inference-runner
mvn package
```

The JAR is `target/java-batch-inference-runner.jar`; it contains its dependencies and has `Main` as its main class.

## Usage

The input is a JSON Lines file in UTF-8. Each line has an `id` (a string or an integer, unique in the file) and an `input` (the text for the model):

```json
{"id": "1", "input": "Hello"}
{"id": "2", "input": "World"}
```

Save those two lines as `input.jsonl` and run them against any server that offers `POST /v1/chat/completions`; `--base-url` is the server address without `/v1`:

```bash
java -jar target/java-batch-inference-runner.jar run --input input.jsonl --output results.jsonl --errors errors.jsonl --state state.db --base-url http://localhost:8080 --model my-model
```

If the server needs a key, put it in the environment variable `OPENAI_API_KEY`, or name another variable with `--api-key-env`. The key is never an argument, and it is not written to any file.

`results.jsonl` gets the finished rows and `errors.jsonl` the failed ones, both in the order of the input. They are written when the run completes, stops in order or reaches the token limit. After a kill, the next run writes them:

```json
{"id":"1","output":"Hello! How can I help?"}
```

```json
{"id":"2","line":2,"error":"HTTP_400","detail":"the server answered HTTP 400"}
```

### Options

| Option | Meaning | Default |
|---|---|---|
| `--max-concurrency N` | Highest number of requests in flight | 5 |
| `--max-attempts N` | Attempts for each row in one run | 3 |
| `--max-total-tokens N` | Stop sending after N tokens, over all runs on the state file | 0 (no limit) |
| `--timeout SECONDS` | Longest wait for one whole answer | 60 |
| `--slow-after SECONDS` | A slower answer lowers the concurrency | half the timeout |
| `--schema FILE` | JSON Schema that every answer must match | none |
| `--price FILE` | Price file for the cost in the report | none |
| `--api-key-env NAME` | Another variable with the API key; it must be set | `OPENAI_API_KEY` if set |
| `--retry-failed` | Send again the rows that failed in an earlier run | off |

### Exit codes

| Code | Meaning |
|---|---|
| 0 | All rows done |
| 1 | The run ended and some rows failed |
| 2 | Wrong usage or configuration |
| 3 | Token limit reached |
| 4 | The run could not go on, for example because the server refused the key |
| 5 | Stopped in order |

### Stop and resume

Ctrl+C or a termination signal stops the run in order: no new row is sent, the rows in flight finish, both files are written and the exit code is 5. Run the same command again to go on.

After a kill, the next run sends the rows that have no recorded result. A row that was in flight at that moment may have reached the server already, so it may be paid twice. The same is true when the connection breaks after a request left. The report lists those rows under `Maybe sent twice`.

A finished row is sent again only if its text, the model or the schema changed. With `--retry-failed`, rows that failed in an earlier run are sent again; a row whose earlier error was `NO_ANSWER` is then marked as maybe sent twice.

### Retries and limits

- No answer, HTTP 408, 429 and 5xx are retried. The wait is the `Retry-After` of the server, or 1, 2, 4… seconds up to 60. A `Retry-After` of more than one hour ends the row.
- Any other HTTP error ends the row at once with `HTTP_<status>`. HTTP 401 ends the run, because no other row could work.
- The token limit is checked after each answer, so the rows in flight at that moment can go over it. With a limit set, a server that reports no token usage ends the run.

### Schema

`--schema` accepts `type`, `required`, `properties`, `items` and `enum`. A schema with any other keyword is refused at the start. The answer of the model must then be JSON; one that does not match goes to the errors file with the reason.

```json
{
  "type": "object",
  "required": ["answer"],
  "properties": {"answer": {"type": "string"}}
}
```

### Prices

The program knows no prices. `--price` reads yours, and the report repeats their date and source:

```json
{
  "input_usd_per_million_tokens": 0.50,
  "output_usd_per_million_tokens": 2.00,
  "date": "2025-01-15",
  "source": "example price list"
}
```

### As a library

The public entry points are in `io.github.trysac.java_batch_inference_runner`:

```java
import io.github.trysac.java_batch_inference_runner.*;
import java.nio.file.Path;

RunConfig config = RunConfig.builder(
    Path.of("input.jsonl"), Path.of("results.jsonl"), Path.of("errors.jsonl"),
    Path.of("state.db"), "http://localhost:8080", "my-model").build();
try (StateStore store = new StateStore(config.statePath())) {
  RunReport report = new BatchRunner(config, store).run();
  System.out.print(report.toText());
}
```

`BatchRunner` reads the API key from the environment variable named by `RunConfig.apiKeyEnv()` (or `OPENAI_API_KEY` when null); a named variable that is missing or blank throws `IllegalArgumentException`. `StateStore` is opened by the caller and closed with try-with-resources. `BatchRunner.run()` throws `BatchException` with a stable code, for example `INVALID_SCHEMA`, `INVALID_PRICE`, `INPUT_UNREADABLE`, `INPUT_CHANGED`, `STATE_UNAVAILABLE`, `KEY_REFUSED`, `NO_TOKEN_USAGE`. `SchemaException` (`INVALID_SCHEMA`) and `BlankInputException` (`BLANK_INPUT`) extend `BatchException`. Call `BatchRunner.stop()` to request an orderly stop.

## Memory

The input is read line by line, and the results stay in SQLite until the end. A run of 10,000 short rows with `-Xmx32m` finished with a peak working set of 162 to 183 MB for the whole process (three runs on Windows 11 with JDK 21 and a local test server). The heap is only part of that figure.

## How to verify

```bash
java scripts/Check.java
```

This is what `make ci` runs: format, lint, tests with coverage, docs, secrets and vulnerabilities. It needs Maven, Semgrep, gitleaks and OSV-Scanner on the PATH. `mvn test` runs the tests alone. The tests use a server on 127.0.0.1 and temporary files; they need no model and no GPU.

There is no external conformance suite for this program, so one was not run. The checks use only the scripted server of the tests, not a real model.

## License

MIT
