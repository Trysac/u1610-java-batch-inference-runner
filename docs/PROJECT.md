# Project record

## Objective

Runs a large JSON Lines file through a chat-completions model and resumes where it stopped, without paying twice for a finished row.

## Scope

- Command line and Java library for batch inference over an OpenAI-compatible `POST /v1/chat/completions` endpoint.
- Input is a UTF-8 JSON Lines file with `id` and `input` per row; results and errors are written to separate JSON Lines files.
- Progress of every row is kept in one SQLite file, so a new run resumes where the last one stopped; a row in flight at a crash may be sent again and is listed in the report.
- Adaptive concurrency: the limit halves on overload, connection errors or slow answers, and grows by one after as many good fast answers as the current limit.
- Retries for no answer, HTTP 408, 429 and 5xx, with `Retry-After` or exponential backoff, a limit of attempts and a limit of total tokens.
- Optional validation of answers against a small JSON Schema subset: `type`, `required`, `properties`, `items` and `enum`; unsupported keywords are refused at start.
- Final report with speed, token totals, cost from a price file with date and source, rows that may have been sent twice, and error causes.
- Single JAR for Java 21; no framework.

Out of scope: provider batch endpoints, distributed runs, and the full JSON Schema standard.

## Timeline

| Date | Event                                                 |
| ---- | ----------------------------------------------------- |
| 2026 | Repository created from the factory utility template. |

## Effort metrics

The values below are recorded when measured.

| Metric                  | Value               |
| ----------------------- | ------------------- |
| Tokens (input / output) | 5444867 / 157746    |
| Hours (human)           | pending measurement |
| Cost (USD)              | 0.2958              |
