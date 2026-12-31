# Architecture

## Components

| Class | Role |
|---|---|
| `Main` | Command line: options, report on the output, exit codes. |
| `StopHook` | Turns a termination signal into an orderly stop of the runner. |
| `RunConfig` | Immutable configuration, checked when it is built. |
| `BatchRunner` | One run: reads the rows, sends them on virtual threads, retries, stops. |
| `ModelClient` | One request to `/v1/chat/completions` with the JDK HTTP client. |
| `AdaptiveLimiter` | Number of requests in flight: down on trouble, up after successes. |
| `RetryPolicy` | Decides whether and when a failed attempt is repeated. Pure function. |
| `StateStore` | State of every row and total of tokens in SQLite; writes the two final files. |
| `SchemaCheck` | Subset of JSON Schema for the answers. |
| `PriceList` | Reads the price file and calculates the cost. |
| `RunReport` | Figures of the run and their text. |
| `Text` | JSON parsing of the input lines and files. |
| `BatchException` | Failure with a stable code; `BlankInputException` and `SchemaException` extend it. |

## One run

1. The schema and the price file are read. A mistake there ends the run before anything is sent.
2. `StateStore` records every line of the input. A line that cannot be used is recorded as failed. A
   row that was in flight when an earlier process died goes back to pending and is marked.
3. `BatchRunner` reads the input again, line by line, and starts one virtual thread for each pending
   row as soon as `AdaptiveLimiter` allows it.
4. Each row is recorded as sent before its request leaves, and as done or failed after its answer.
5. When no row is left, or the run stops, the results and errors files are written from SQLite.

## Rules

- The state file belongs to one process at a time; a second one is refused.
- `StateStore` guards its only connection with a lock, so any thread may call it.
- Neither the input nor the results are ever held whole in memory.
- Each final file is written beside its place and then moved, so a reader never sees half of it.

The reasons are in the [decisions](decisions/).
