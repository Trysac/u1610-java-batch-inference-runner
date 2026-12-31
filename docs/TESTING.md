# Testing

## Running

```sh
mvn test                  # JUnit 5 and jqwik tests, with a JaCoCo report in target/site/jacoco/
java scripts/Check.java   # every gate, as CI and the factory run it
```

## Policy

- Line coverage of the library (measured by JaCoCo) must stay at or above 80 %; the gate fails below it.
- Tests exercise the public API. They assert every observable effect: returned values, thrown exceptions (`assertThrows`) and their messages.
- Property tests (jqwik `@Property`) state invariants such as idempotence or round trips.
- Each bug fix starts with a failing test that reproduces it.
- Tests use only 127.0.0.1: `LocalModel` is an HTTP server inside the test process whose answers each test scripts. No test needs a model, a key or the internet.
- Tests do not depend on their order.
- `ProcessTest` builds the JAR and runs it in child JVMs: the single JAR, processes killed at random moments, an orderly stop, and 10,000 rows with a 32 MB heap. It needs `mvn` on the PATH. A failure of the random test prints its seed.

## Tiers

All tests run in the local tier. There is no external conformance suite; the process tests use the same local `LocalModel` server and temporary files as the other tests.

## Layout

Tests live in `src/test/java/io/github/trysac/java_batch_inference_runner/`: `AdaptiveLimiterTest`, `BatchRunnerTest`, `BatchRunnerPropertyTest`, `BlankInputExceptionTest`, `MainTest`, `ModelClientTest`, `ProcessTest`, `RetryPolicyTest`, `RunConfigTest`, `SchemaCheckTest`, `StateStoreTest` and `TextTest`. Helpers in the same package are `BatchFiles`, `ExitOnInput`, `JavaProcess` and `LocalModel`. Fixtures are in `src/test/resources/fixtures/` (`price.json` and `schema.json`).
