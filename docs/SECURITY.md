# Security notes

## Threat model

`io.github.trysac:java-batch-inference-runner` reads local files, sends their text to the server that the user names, and writes the answers to local files. The main risks are:

- **Data in clear text**: the state file and the results hold the answers of the model as they came. Nothing is encrypted and the files get the default permissions of the directory. Keep them where only the right people can read them.
- **Data on the network**: every `input` goes to `--base-url`. Plain `http://` is accepted, because local servers use it; use `https://` for any other server. TLS verification is never disabled.
- **Leaked keys**: the API key comes only from an environment variable named by `--api-key-env`, or from `OPENAI_API_KEY` when no name is given. There is no option for the key itself, and it is not written to the state, results, errors or report. A variable that was named must be set and non-blank, otherwise the run is refused. The key must contain printable ASCII characters that an HTTP header can carry. `gitleaks` runs in the local gates and in CI.
- **Untrusted input and answers**: both are parsed as JSON data and never executed. SQL uses bound parameters. An answer can be checked with `--schema`, but the check is only the subset `type`, `required`, `properties`, `items` and `enum`; an unsupported keyword is refused, and the meaning of an answer is not judged.
- **Cost**: a mistake can send many paid requests. `--max-total-tokens` and `--max-attempts` limit them. The token limit is checked after each answer, so the rows in flight can go over it. With a token limit set, a server that reports no token usage ends the run.
- **State file access**: the SQLite state file is opened with exclusive locking and belongs to one process at a time; a second run is refused with `STATE_UNAVAILABLE`.
- **Supply chain**: the JAR contains SQLite JDBC, with its native library, and Jackson. Every plugin and dependency has an exact version in `pom.xml`, OSV-Scanner checks every artifact that Maven resolves, Dependabot runs weekly, and actions are pinned by commit SHA.
- **Insecure code**: Error Prone and javac `-Xlint:all` with warnings as errors, and the factory's Semgrep rules; fix the code instead of silencing it.

## Publishing

Releases are git tags; publishing to Maven Central needs a namespace account and a signing key, which are never stored in the repository.

To report a vulnerability, use the repository's issue tracker.
