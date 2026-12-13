# 0013. Integration tests on LocalStack, security regression tests with real tokens

Status: Accepted, 2026-12-13

## Context

Unit tests mock the AWS clients, so they cannot show that a request really lands in Kinesis or
that a query really reads DynamoDB items in the stored format. The token check is unit tested
with already decoded tokens, which skips signature, key lookup and algorithm handling: the part
attackers aim at. Tests against a real AWS environment cost money and need credentials.

LocalStack images released after March 2026 need an account and an auth token. A public project
that anyone can clone and test must not depend on a secret.

## Decision

- Integration tests are `*IT` classes next to the unit tests, run by Maven Failsafe in the
  `verify` phase. `./mvnw test` stays fast and needs no Docker; `./mvnw verify` runs everything.
- AWS is emulated by LocalStack started through Testcontainers, pinned to `4.12`, the last
  release that runs without an account. One container per test JVM, tables and stream named
  like in `infra/stack.yaml`, LocalStack's fixed dummy credentials. Services load eagerly, so
  the Kinesis emulator is installed during container start, not inside a test.
- The API runs whole, on a random port, called over real HTTP. Only the two AWS clients are
  replaced, pointed at LocalStack; no production code knows about tests.
- Tokens are real: an RSA key pair per test run, its public half served as JWKS by a small JDK
  HTTP server, so the API fetches keys and verifies signatures exactly as with Cognito. The
  attack cases are listed in `docs/security.md`.
- The Lambdas are tested one level lower: the handler is called with a Kinesis batch and works
  against DynamoDB in LocalStack. Running the jar as a Lambda with an event source mapping in
  LocalStack would also need the Lambda runtime images and access to the Docker socket, for a
  part that is AWS configuration (retries, bisect, dead-letter queue) and is checked on np.
- `scripts/check.sh` runs the integration tests when Docker is running and reports them as
  skipped otherwise.

## Consequences

- The AWS wiring and the token check are tested on every build, offline and for free.
- The pinned image gets no further updates. It only ever runs locally inside tests, never
  deployed; when it stops matching AWS closely enough, the options are a free LocalStack account
  with the token in an environment variable, or AWS's own DynamoDB Local plus a Kinesis emulator.
- `./mvnw verify` needs Docker and takes longer: the first run pulls the LocalStack image (about
  1 GB) and installs the Kinesis emulator each time the container starts.
