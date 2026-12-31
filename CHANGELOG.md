# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- Batch runner for chat-completions servers, as a library and as a single JAR.
- Progress in SQLite, resume after a stop or a kill, and a list of the rows maybe sent twice.
- Adaptive concurrency, retries by kind of error, `Retry-After`, and limits of attempts and tokens.
- Orderly stop with its own exit code.
- Check of the answers against a subset of JSON Schema.
- Report with speed, cost from a price file, and causes of error.
- Initial project structure from the factory utility template.
