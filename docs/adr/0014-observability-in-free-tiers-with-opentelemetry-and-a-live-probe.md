# 0014. Observability in free tiers: alarms, a live probe and OpenTelemetry traces in X-Ray

Status: Accepted, 2026-12-14

## Context

Until step 21 a failure was visible only to someone reading logs: a crashed Lambda, a stuck
stream, a stopped API or a deploy that opened an endpoint by mistake went unnoticed. A request
could not be followed from the API through the stream to the Lambdas. The project is a public
portfolio app with a hard cost limit, so paid observability products (Dynatrace, Datadog) are out,
and everything must fit the AWS free tiers.

In February 2026 AWS put the X-Ray SDKs and daemon into maintenance mode and recommends
OpenTelemetry for new work.

## Decision

- **Alerts:** one SNS topic in the bootstrap stack, so the email subscription is confirmed once
  and survives `destroy.sh np`. Only CloudWatch of this account may publish to it. No KMS key:
  CloudWatch can publish to an encrypted topic only with a customer managed key (1 USD a month).
- **Alarms:** at most 10 in total (free tier), now 7: errors of both functions, messages in the
  dead-letter queue, stream lag, API health, probe errors, security probe breaches. No OK actions,
  so a fresh environment does not email on every deploy. A runbook per alarm lives in
  `docs/deployment.md`.
- **Live probe:** a Lambda in the default VPC calls the API over its private IP, so the API port
  stays closed to the internet. It holds no credentials and tries what an outsider could (no
  token, forged, `alg: none`, expired, foreign issuer, token in the query, closed paths and
  methods, foreign origin). Results become metrics through Embedded Metric Format in its logs, so
  no VPC endpoint or NAT is needed. Attacks that need real credentials stay in the build tests
  (ADR 0013).
- **Tracing:** OpenTelemetry everywhere, exported to X-Ray. The Lambdas use the SDK directly
  with Lambda's active tracing and send spans over UDP to the X-Ray endpoint next to the function:
  no layer, no collector. The API uses Spring Boot's OpenTelemetry starter and sends spans over
  OTLP to the CloudWatch agent on the instance, which listens on localhost only. One AWS SDK
  instrumentation adds a span per DynamoDB and Kinesis call in all three.
- **One trace across the stream:** the API writes the W3C `traceparent` of a traced request into
  each Kinesis record (optional field of the event schema); the demand-counter counts that event in
  a span of the same trace.
- **Sampling and abuse:** the API traces 20 % of requests in `np` and 5 % in `pr`, and ignores
  trace headers sent by callers, so nobody outside can force tracing of every request (and fill the
  free tier) or pick trace ids.

## Consequences

- Failures and security regressions reach the owner by email within minutes; the dashboard and
  the trace map show where.
- Monthly cost stays at zero within the free tiers: 7 of 10 alarms, 2 custom metrics, one
  dashboard, X-Ray far below 100,000 traces. Adding alarms later needs a count check.
- The API's tracing depends on the CloudWatch agent, installed by user data on first boot; an
  instance older than step 21f needs to be recreated.
- The probe Lambda in a VPC can make `destroy` slower: AWS releases its network interface with a
  delay, and the security groups can only be deleted after that.
- Two versions of the same OpenTelemetry setup exist (Lambda class, Spring configuration); the
  SDK and instrumentation versions must stay on one release train (instrumentation BOM).
