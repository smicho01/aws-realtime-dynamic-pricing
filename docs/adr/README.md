# Architecture decision records

Short records of the decisions that shape the system: the context, what was decided, and what
it costs. A decision that changes later gets a new record that supersedes the old one; old
records are not rewritten.

| # | Decision | Status |
|---|---|---|
| [0001](0001-partition-events-by-product.md) | Partition the events stream by product id | Accepted |
| [0002](0002-java-21-lambdas-with-snapstart.md) | Java 21 Lambdas with SnapStart | Accepted |
| [0003](0003-count-on-the-stream-price-on-a-schedule.md) | Count demand on the stream, set prices on a schedule | Accepted |
| [0004](0004-cloudformation-with-change-set-scripts.md) | CloudFormation deployed by scripts with a plan step | Accepted |
| [0005](0005-api-on-ec2-managed-through-ssm.md) | API on EC2, managed through Systems Manager | Accepted |
| [0006](0006-exactly-once-counting-with-a-transaction.md) | Exactly-once counting with a DynamoDB transaction | Accepted |
| [0007](0007-optimistic-locking-and-price-history-in-one-transaction.md) | Optimistic locking, price history in the same transaction | Accepted |
| [0008](0008-contracts-checked-by-tests.md) | Contracts as committed files, checked by tests | Accepted |
| [0009](0009-environment-settings-in-the-jar.md) | Environment settings in the jar, not in EC2 user data | Accepted |
| [0010](0010-one-events-table-with-hourly-partitions.md) | One events table in the data lake, hourly partitions with projection | Accepted |
| [0011](0011-saved-queries-with-execution-parameters.md) | Saved queries in the stack, with execution parameters and a catalogue snapshot | Accepted |
| [0012](0012-api-authentication-with-cognito-client-credentials.md) | API authentication with Cognito, OAuth2 client credentials | Accepted |
| [0013](0013-integration-tests-on-localstack.md) | Integration tests on LocalStack, security regression tests with real tokens | Accepted |
| [0014](0014-observability-in-free-tiers-with-opentelemetry-and-a-live-probe.md) | Observability in free tiers: alarms, a live probe and OpenTelemetry traces in X-Ray | Accepted |
| [0015](0015-fake-demand-protection.md) | Fake demand: count once per session, hold rises not backed by orders | Accepted |
| [0016](0016-https-with-acm-and-a-load-balancer.md) | HTTPS with an ACM certificate on a load balancer, under the project's own domain | Accepted |
| [0017](0017-rate-limits-at-the-edge-and-per-client.md) | Rate limits in two layers: per address at the edge, per client in the API | Accepted |

Format: context, decision, consequences. One page at most.
