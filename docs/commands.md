# Commands

Reference of the commands used in this project, grouped by service. Each command is explained
once; the scripts in `scripts/` use the same calls.

## Choose the environment first

Most commands below use these variables. Set them once per terminal session:

```bash
export AWS_REGION=eu-west-2
export ENV=np
export STACK=realtime-dynamic-pricing-${ENV}
export BOOTSTRAP_STACK=realtime-dynamic-pricing-bootstrap
```

## Contents

- [Account](#account)
- [CloudFormation](#cloudformation)
- [Budgets](#budgets)
- [SSM Parameter Store](#ssm-parameter-store)
- [DynamoDB](#dynamodb)
- [Kinesis Data Stream](#kinesis-data-stream)
- [Demand counter Lambda](#demand-counter-lambda)
- [Pricing Lambda](#pricing-lambda)
- [Data lake](#data-lake)
- [Alarms](#alarms)
- [Tracing (X-Ray)](#tracing-x-ray)
- [Web firewall](#web-firewall)
- [API authentication (Cognito)](#api-authentication-cognito)
- [Traffic generator](#traffic-generator)
- [Demo UI](#demo-ui)
- [Java build](#java-build)
- [Spring Boot API](#spring-boot-api)
- [API contract (OpenAPI)](#api-contract-openapi)
- [API on EC2](#api-on-ec2)
- [Script checks](#script-checks)

## Account

### Check which account and user the CLI uses

```bash
aws sts get-caller-identity
```

Returns the account id, user id and ARN. Run it before any deploy to make sure you target the
right account.

## CloudFormation

### Validate a template

```bash
aws cloudformation validate-template --template-body file://infra/stack.yaml
```

Checks the syntax and lists the parameters. It does not check that resource properties are valid;
`cfn-lint` does much more (`pip install cfn-lint`, then `cfn-lint infra/*.yaml`).

### Show stack status and outputs

```bash
aws cloudformation describe-stacks --stack-name "$STACK" \
  --query "Stacks[0].[StackStatus, Outputs]" --output json
```

### Show stack events

```bash
aws cloudformation describe-stack-events --stack-name "$STACK" \
  --query "StackEvents[0:15].[Timestamp, LogicalResourceId, ResourceStatus, ResourceStatusReason]" \
  --output table
```

The newest events come first. Use it when a deploy fails to see which resource failed and why.

### List resources in a stack

```bash
aws cloudformation list-stack-resources --stack-name "$STACK" \
  --query "StackResourceSummaries[].[LogicalResourceId, ResourceType, ResourceStatus]" \
  --output table
```

### List all stacks of this project

```bash
aws cloudformation list-stacks \
  --stack-status-filter CREATE_COMPLETE UPDATE_COMPLETE ROLLBACK_COMPLETE \
  --query "StackSummaries[?starts_with(StackName, 'realtime-dynamic-pricing')].[StackName, StackStatus]" \
  --output table
```

## Budgets

### Show the budget and current spend

```bash
aws budgets describe-budget \
  --account-id "$(aws sts get-caller-identity --query Account --output text)" \
  --budget-name realtime-dynamic-pricing-monthly \
  --query "Budget.[BudgetLimit.Amount, CalculatedSpend.ActualSpend.Amount, CalculatedSpend.ForecastedSpend.Amount]" \
  --output table
```

Columns: limit, actual spend this month, forecast. Spend data refreshes a few times a day,
not in real time.

## SSM Parameter Store

### Read the environment marker

```bash
aws ssm get-parameter --name "/realtime-dynamic-pricing/${ENV}/environment" \
  --query "Parameter.Value" --output text
```

Prints `np` when the environment stack is deployed.

## DynamoDB

```bash
export PRODUCTS_TABLE=realtime-dynamic-pricing-${ENV}-products
```

### Count products

```bash
aws dynamodb scan --table-name "$PRODUCTS_TABLE" --select COUNT --query Count --output text
```

`--select COUNT` returns only the number of items, not the items themselves. A scan still reads
the whole table, which is fine for 30 items and expensive for millions.

### Read one product

```bash
aws dynamodb get-item --table-name "$PRODUCTS_TABLE" \
  --key '{"productId": {"S": "p-001"}}' --output json
```

The key and the result use DynamoDB JSON: every value carries its type, `S` for string,
`N` for number (sent as a string to keep decimals exact).

### List products as a table

```bash
aws dynamodb scan --table-name "$PRODUCTS_TABLE" \
  --query "Items[].[productId.S, category.S, basePrice.N, currentPrice.N, stock.N]" \
  --output table
```

### Change the stock of one product

```bash
aws dynamodb update-item --table-name "$PRODUCTS_TABLE" \
  --key '{"productId": {"S": "p-001"}}' \
  --update-expression "SET stock = :stock" \
  --expression-attribute-values '{":stock": {"N": "3"}}' \
  --return-values UPDATED_NEW
```

Useful later to test the low-stock pricing rule.

### Reset all prices to base

```bash
./scripts/seed-products.sh "$ENV"
```

## Kinesis Data Stream

```bash
export STREAM=realtime-dynamic-pricing-${ENV}-events
```

### Check stream status

```bash
aws kinesis describe-stream-summary --stream-name "$STREAM" \
  --query "StreamDescriptionSummary.[StreamStatus, OpenShardCount, RetentionPeriodHours]" --output table
```

### Read everything in the stream

```bash
./scripts/read-stream.sh "$ENV"
```

Prints every record of the first shard, decoded, from the oldest one still retained. A single
`GetRecords` call can return only part of a shard (or nothing at all), so the script follows
`NextShardIterator` until `MillisBehindLatest` is 0.

### Count events by type and product

```bash
./scripts/read-stream.sh "$ENV" | jq -s 'group_by(.type) | map({type: .[0].type, count: length})'
./scripts/read-stream.sh "$ENV" | jq -s 'group_by(.productId) | map({productId: .[0].productId, count: length}) | sort_by(-.count)'
```

`jq -s` (slurp) reads all lines into one array first, so they can be grouped.

### Send a record directly, bypassing the API

```bash
aws kinesis put-record --stream-name "$STREAM" --partition-key p-001 \
  --cli-binary-format raw-in-base64-out \
  --data '{"schemaVersion":1,"eventId":"00000000-0000-0000-0000-000000000001","type":"view","productId":"p-001","sessionId":"s-cli","occurredAt":"2026-12-09T17:00:00Z","receivedAt":"2026-12-09T17:00:00Z"}'
```

`--cli-binary-format raw-in-base64-out` lets you pass plain JSON; without it AWS CLI v2 expects
base64. Useful later to send malformed records and test how consumers handle them.

## Demand counter Lambda

```bash
export FUNCTION=realtime-dynamic-pricing-${ENV}-demand-counter
export DEMAND_TABLE=realtime-dynamic-pricing-${ENV}-demand
export PROCESSED_TABLE=realtime-dynamic-pricing-${ENV}-processed-events
```

### Show the function, its live version and SnapStart state

```bash
aws lambda get-alias --function-name "$FUNCTION" --name live --query FunctionVersion --output text
aws lambda get-function-configuration --function-name "$FUNCTION" --qualifier live \
  --query "[Version, Runtime, Architectures[0], MemorySize, SnapStart, LastUpdateStatus]" --output json
```

`SnapStart.OptimizationStatus` is `On` for a published version with a snapshot.

### Show the event source mapping

```bash
aws lambda list-event-source-mappings --function-name "$FUNCTION:live" \
  --query "EventSourceMappings[].[State, BatchSize, LastProcessingResult]" --output table
```

`State` should be `Enabled`. `LastProcessingResult` is `OK`, or `PROBLEM: ...` when invocations fail.

### Follow the logs

```bash
aws logs tail "/aws/lambda/$FUNCTION" --follow --format short
aws logs tail "/aws/lambda/$FUNCTION" --since 15m --filter-pattern '"Skipping invalid record"'
```

Each application line is one JSON object (`level`, `message` and fields). `START`, `END` and
`REPORT` lines come from Lambda; `REPORT` shows duration, memory and, after a cold start,
`Restore Duration` for SnapStart.

### Logs Insights: counted events over time

In the CloudWatch console, Logs Insights, select the log group and run:

```
filter message = "Batch processed"
| stats sum(records) as records, sum(counted) as counted, sum(duplicates) as duplicates,
        sum(repeatSessionSignals) as repeats, sum(skipped) as skipped, sum(failed) as failed by bin(5m)
| sort bin(5m) desc
```

And the invalid records:

```
filter level = "WARN"
| fields @timestamp, sequenceNumber, partitionKey, reason, data
| sort @timestamp desc
| limit 20
```

### Read the demand of one product

```bash
aws dynamodb query --table-name "$DEMAND_TABLE" \
  --key-condition-expression "productId = :p" \
  --expression-attribute-values '{":p": {"S": "p-001"}}' \
  --query "Items[].[minute.S, views.N, carts.N, orders.N]" --output table
```

A counter that never received an event is missing from the item, so it shows as `None`.

### Count processed event ids

```bash
aws dynamodb scan --table-name "$PROCESSED_TABLE" --select COUNT --query Count --output text
```

### Test exactly-once counting

Send the same event twice. Both calls return `202`, but the counter grows only once:

```bash
EVENT="[{\"eventId\": \"$(uuidgen)\", \"type\": \"order\", \"productId\": \"p-002\",
  \"sessionId\": \"s-dup\", \"occurredAt\": \"$(date -u +%Y-%m-%dT%H:%M:%SZ)\"}]"
api -X POST "$API_URL/events" -H 'Content-Type: application/json' -d "$EVENT"; echo
api -X POST "$API_URL/events" -H 'Content-Type: application/json' -d "$EVENT"; echo
```

Strictly, the two copies get different `receivedAt` values; when they fall into different
minutes the second one is still skipped, because the event id decides, not the minute.

### Send an invalid record

```bash
aws kinesis put-record --stream-name "$STREAM" --partition-key p-001 \
  --cli-binary-format raw-in-base64-out --data 'this is not json'
```

The function logs `Skipping invalid record` and carries on; nothing goes to the dead-letter queue.
`price_changed` events from the pricing function are not invalid: they are counted as `ignored`
in the `Batch processed` line.

### Inspect the dead-letter queue

```bash
./scripts/inspect-dlq.sh "$ENV"            # show failed batches and their records
./scripts/inspect-dlq.sh "$ENV" --delete   # show, then remove them
```

## Pricing Lambda

```bash
export PRICING_FUNCTION=realtime-dynamic-pricing-${ENV}-pricing
export PRODUCTS_TABLE=realtime-dynamic-pricing-${ENV}-products
```

### Show the schedule

```bash
aws scheduler get-schedule --name "$PRICING_FUNCTION" \
  --query "[State, ScheduleExpression, Target.Arn]" --output json
```

### Show the pricing mode

```bash
aws lambda get-function-configuration --function-name "$PRICING_FUNCTION" --qualifier live \
  --query "Environment.Variables.{mode: PRICING_MODE, cooldown: PRICING_COOLDOWN_MINUTES, step: PRICING_MAX_STEP_PERCENT}"
aws logs tail "/aws/lambda/$PRICING_FUNCTION" --since 1h --filter-pattern '"Pricing rules loaded"'
```

`--qualifier live` shows what the schedule really runs. Switch the mode for one deploy with
`PRICING_MODE=standard ./scripts/deploy.sh np` (see [deployment](deployment.md#pricing-mode)).

### Run the pricing once, now

```bash
aws lambda invoke --function-name "$PRICING_FUNCTION" --qualifier live \
  --cli-binary-format raw-in-base64-out --payload '{}' /dev/stdout
```

Prints the run summary, for example
`{"products":30,"raised":1,"lowered":0,"unchanged":29,"cooldown":0,...}`. A manual run is an
ordinary run: it can change prices, and the cooldown counts from it.

### Send a burst of demand

```bash
./scripts/send-events.sh "$ENV" p-005 20 order                  # 20 orders, worth 200 views
./scripts/send-events.sh "$ENV" p-005 200                       # 200 views from 200 sessions
./scripts/send-events.sh "$ENV" p-005 200 view same-session     # 200 views from one session
```

The demand score is `views + 3 x carts + 10 x orders` over 15 minutes, compared with the
product's `baselineDemand` (p-005: 25). Score 200 is eight times the baseline, enough for the
target to reach the ceiling.

Two protections against fake demand (step 22) decide what counts:

- A view or cart counts once per session, product and 15 minutes. The third command adds one
  view, not 200; the demand-counter logs the rest as `repeatSessionSignals`.
- From twice the baseline, a rise needs at least 5 % of the score from orders. 200 views
  without orders are held: the pricing log shows `Price rise held, demand not backed by orders`
  and the run summary `heldAnomalies`. The 20 orders raise the price.

### Watch the prices

```bash
aws dynamodb scan --table-name "$PRODUCTS_TABLE" \
  --query "sort_by(Items, &productId.S)[].[productId.S, basePrice.N, currentPrice.N, demandScore.N, version.N, lastPriceChangeAt.S]" \
  --output table
while true; do api "$API_URL/products/p-005" | jq -c '{currentPrice, priceUpdatedAt}'; sleep 30; done
```

### Watch trending

```bash
api "$API_URL/products/trending?limit=5" | jq -c '.[] | {productId, demandScore, currentPrice}'
```

Highest `demandScore` first; products without demand are left out, so a quiet shop returns
`[]`. `limit` is 1 to 30, default 10. The score is the one of the last pricing run, so it is
at most a minute old.

`API_URL` comes from [API on EC2](#api-on-ec2), `api` (curl with a token) from
[A token for curl](#a-token-for-curl-in-this-shell).

### Follow the logs

```bash
aws logs tail "/aws/lambda/$PRICING_FUNCTION" --follow --format short
aws logs tail "/aws/lambda/$PRICING_FUNCTION" --since 1h --filter-pattern '"Price changed"'
```

### Read the price history of one product

```bash
aws dynamodb query --table-name "realtime-dynamic-pricing-${ENV}-price-history" \
  --key-condition-expression "productId = :p" \
  --expression-attribute-values '{":p":{"S":"p-005"}}' \
  --query "Items[].[changedAt.S, previousPrice.N, newPrice.N, demandScore.N]" --output table
api "$API_URL/products/p-005/price-history?hours=2" | jq -c '.changes[] | [.changedAt, .previousPrice, .newPrice, .demandScore]'
```

Every change is in the table and in the stream: the table feeds the chart (7 days, TTL), the
`price_changed` event is the long-term audit trail.

### Read the price changes in the stream

```bash
./scripts/read-stream.sh "$ENV" | jq -c 'select(.type == "price_changed")
  | {productId, previousPrice, newPrice, demandScore, decidedAt}'
./scripts/read-stream.sh "$ENV" | jq -r 'select(.type == "price_changed") | .reason'
```

### Logs Insights: price changes and runs

```
filter message = "Price changed"
| fields @timestamp, productId, previousPrice, newPrice, targetPrice, demandScore, baselineScore
| sort @timestamp desc
| limit 50
```

The fake-demand metrics of each run, with the busiest product of the minute before last:

```
filter message = "Pricing metrics"
| fields @timestamp, DemandAnomaliesHeld, MaxEventsPerProductPerMinute, busiestProductId
| sort @timestamp desc
| limit 30
```

Rises held by the anomaly guard, with the counts behind them:

```
filter message = "Price rise held, demand not backed by orders"
| fields @timestamp, productId, views, carts, orders, demandScore, baselineScore, price, targetPrice
| sort @timestamp desc
| limit 50
```

```
filter message = "Pricing run finished"
| stats sum(raised) as raised, sum(lowered) as lowered, sum(heldAnomalies) as held, sum(cooldown) as cooldown,
        sum(conflicts) as conflicts, sum(errors) as errors, sum(scoresUpdated) as scores,
        avg(durationMs) as avgMs by bin(15m)
| sort bin(15m) desc
```

### Pause the pricing

```bash
aws lambda put-function-concurrency --function-name "$PRICING_FUNCTION" --reserved-concurrent-executions 0
aws lambda delete-function-concurrency --function-name "$PRICING_FUNCTION"   # resume
```

Reserved concurrency 0 lets no invocation run, so the schedule's calls are dropped and prices
freeze. Handy for checking prices by hand. Remember to resume; `destroy.sh` removes it anyway.

## Data lake

```bash
export DATA_BUCKET=$(aws cloudformation describe-stacks --stack-name "$STACK" \
  --query "Stacks[0].Outputs[?OutputKey=='DataBucketName'].OutputValue" --output text)
export FIREHOSE=realtime-dynamic-pricing-${ENV}-events
```

### Check the delivery stream

```bash
aws firehose describe-delivery-stream --delivery-stream-name "$FIREHOSE" \
  --query "DeliveryStreamDescription.[DeliveryStreamStatus, Source.KinesisStreamSourceDescription.KinesisStreamARN]" \
  --output table
```

### List the event files

```bash
aws s3 ls "s3://${DATA_BUCKET}/events/" --recursive --human-readable | tail -n 20
```

One folder per hour of arrival (UTC), one gzip file per minute while events flow.

### Read one file

```bash
aws s3 cp "s3://${DATA_BUCKET}/<key from the list>" - | gunzip | head -n 5
```

### Check delivery errors

```bash
aws s3 ls "s3://${DATA_BUCKET}/errors/" --recursive | tail -n 5
aws logs tail "/aws/kinesisfirehose/${FIREHOSE}" --since 1h
```

Both empty means every record was delivered.

### Query with Athena

`scripts/athena-query.sh` runs a query in the workgroup of the environment, waits for it and
prints the result as a table with the bytes scanned. The table is `events` in the database
`dynamic_pricing_<env>`. Column names are lowercase.

```bash
./scripts/athena-query.sh "$ENV" "SELECT type, count(*) AS events FROM events GROUP BY type ORDER BY type"
```

Events per hour, last 6 hours only (the `dt` filter limits the scan):

```bash
./scripts/athena-query.sh "$ENV" "
SELECT dt, type, count(*) AS events
FROM events
WHERE dt >= date_format(current_timestamp - interval '6' hour, '%Y-%m-%d-%H')
GROUP BY dt, type
ORDER BY dt, type"
```

Price changes of one product with the reason:

```bash
./scripts/athena-query.sh "$ENV" "
SELECT decidedat, previousprice, newprice, demandscore, baselinescore, reason
FROM events
WHERE type = 'price_changed' AND productid = 'p-005'
ORDER BY decidedat DESC
LIMIT 10"
```

Delay between the shop's clock and the API, a quick check of client clocks:

```bash
./scripts/athena-query.sh "$ENV" "
SELECT approx_percentile(date_diff('millisecond', from_iso8601_timestamp(occurredat),
                                   from_iso8601_timestamp(receivedat)), 0.5) AS median_ms
FROM events
WHERE type IN ('view', 'cart', 'order')"
```

### Run a saved query

The saved queries are described in the [deployment guide](deployment.md#saved-queries). The
script lists them, checks the number of values and quotes them.

```bash
./scripts/athena-saved-query.sh "$ENV"
./scripts/athena-saved-query.sh "$ENV" funnel-by-product 2026-12-13-09 2026-12-13-12
./scripts/athena-saved-query.sh "$ENV" price-history p-007 2026-12-13-09 2026-12-13-12
./scripts/athena-saved-query.sh "$ENV" why-price-changed p-007 "2026-12-13 14:32" "2026-12-13 14:32" "2026-12-13 14:32"
./scripts/athena-saved-query.sh "$ENV" trending-by-hour 2026-12-13-09 2026-12-13-12
./scripts/athena-saved-query.sh "$ENV" revenue-dynamic-vs-base 2026-12-13-09 2026-12-13-12
```

The current hour in the format of `dt`: `date -u +%Y-%m-%d-%H`.

A parameterized query of your own: values follow the query as SQL literals.

```bash
./scripts/athena-query.sh "$ENV" "SELECT type, count(*) FROM events WHERE dt = ? GROUP BY type" "'$(date -u +%Y-%m-%d-%H)'"
```

### Refresh the catalogue snapshot

```bash
./scripts/export-catalog.sh "$ENV"
./scripts/athena-query.sh "$ENV" "SELECT productid, name, baseprice, exportedat FROM products ORDER BY productid LIMIT 5"
```

### Show the table definition

```bash
aws glue get-table --database-name "dynamic_pricing_${ENV}" --name events \
  --query "Table.[StorageDescriptor.Columns[].Name, Parameters]" --output json
```

## Alarms

### Open the dashboard

```bash
open "https://${AWS_REGION}.console.aws.amazon.com/cloudwatch/home?region=${AWS_REGION}#dashboards/dashboard/realtime-dynamic-pricing-${ENV}"
```

### Show the state of every alarm

```bash
aws cloudwatch describe-alarms \
  --alarm-name-prefix "realtime-dynamic-pricing-$ENV-" \
  --query "MetricAlarms[].[AlarmName, StateValue, StateUpdatedTimestamp]" \
  --output table
```

### Show why an alarm changed state

```bash
aws cloudwatch describe-alarm-history \
  --alarm-name "realtime-dynamic-pricing-$ENV-demand-counter-dlq" \
  --history-item-type StateUpdate \
  --query "AlarmHistoryItems[].[Timestamp, HistorySummary]" \
  --output table
```

### Check the email subscription

```bash
TOPIC_ARN=$(aws cloudformation describe-stacks --stack-name "$BOOTSTRAP_STACK" \
  --query "Stacks[0].Outputs[?OutputKey=='AlertsTopicArn'].OutputValue" --output text)
aws sns list-subscriptions-by-topic --topic-arn "$TOPIC_ARN" \
  --query "Subscriptions[].[Protocol, SubscriptionArn]" --output table
```

`PendingConfirmation` means the link in the confirmation email was not clicked yet.

### Check the API health now

Runs the probe once, the way the schedule does, and prints the result:

```bash
./scripts/probe-api.sh "$ENV"
```

### Run the security probe now

Tries every attack of the live probe and prints one line per attempt. All must be `BLOCKED`:

```bash
./scripts/probe-api.sh "$ENV" security
```

Without the script:

```bash
aws lambda invoke \
  --function-name "realtime-dynamic-pricing-$ENV-api-probe" \
  --payload '{"check":"security"}' \
  --cli-binary-format raw-in-base64-out \
  /dev/stdout | jq
```

### Security probe runs in the logs (Logs Insights)

```bash
QUERY_ID=$(aws logs start-query \
  --log-group-name "/aws/lambda/realtime-dynamic-pricing-$ENV-api-probe" \
  --start-time "$(( $(date +%s) - 86400 ))" \
  --end-time "$(date +%s)" \
  --query-string 'filter message like /Security probe (finished|breach)/
    | fields @timestamp, message, attempts, blocked, SecurityProbeBreaches
    | sort @timestamp desc' \
  --query queryId --output text)
sleep 5
aws logs get-query-results --query-id "$QUERY_ID" --output json \
  | jq -r '.results[] | map(.value) | @tsv'
```

### Follow the probe logs

```bash
aws logs tail "/aws/lambda/realtime-dynamic-pricing-$ENV-api-probe" --follow --format short
```

### API health over the last hours

```bash
aws cloudwatch get-metric-statistics \
  --namespace RealtimeDynamicPricing \
  --metric-name ApiHealthy \
  --dimensions Name=Environment,Value="$ENV" \
  --start-time "$(date -u -v-3H +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -d '-3 hours' +%Y-%m-%dT%H:%M:%SZ)" \
  --end-time "$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
  --period 900 \
  --statistics Minimum \
  --query "sort_by(Datapoints, &Timestamp)[].[Timestamp, Minimum]" \
  --output table
```

`1.0` means every check in those 15 minutes was healthy.

### Test that alarms reach the inbox

```bash
./scripts/test-alerts.sh "$ENV"
```

### Send only the email, without waiting for a metric

Sets the alarm state by hand. It goes back to the real state at the next evaluation.

```bash
aws cloudwatch set-alarm-state \
  --alarm-name "realtime-dynamic-pricing-$ENV-pricing-errors" \
  --state-value ALARM \
  --state-reason "Manual test of the alert email"
```

## Tracing (X-Ray)

### Open the traces

```bash
open "https://${AWS_REGION}.console.aws.amazon.com/cloudwatch/home?region=${AWS_REGION}#xray:traces/query"
```

Trace Map (`#xray:service-map/map`) shows the API and the functions with DynamoDB and Kinesis
behind them.

### List the traces of the last 10 minutes

```bash
aws xray get-trace-summaries \
  --start-time "$(( $(date +%s) - 600 ))" \
  --end-time "$(date +%s)" \
  --query "TraceSummaries[].[Id, Duration, HasError, EntryPoint.Name]" \
  --output table
```

### Show one trace as segments

```bash
aws xray batch-get-traces --trace-ids <trace id> \
  --query "Traces[0].Segments[].Document" --output text \
  | jq -r '[.name, ((.end_time - .start_time) * 1000 | floor | tostring) + " ms"] | @tsv'
```

### Only the API requests that failed

```bash
aws xray get-trace-summaries \
  --start-time "$(( $(date +%s) - 3600 ))" \
  --end-time "$(date +%s)" \
  --filter-expression 'service("realtime-dynamic-pricing-'"$ENV"'-api") AND (fault OR error)' \
  --query "TraceSummaries[].[Id, Duration, Http.HttpURL, Http.HttpStatus]" --output table
```

### Requests whose events were counted in the same trace

```bash
aws xray get-trace-summaries \
  --start-time "$(( $(date +%s) - 600 ))" \
  --end-time "$(date +%s)" \
  --filter-expression 'service("realtime-dynamic-pricing-'"$ENV"'-api") AND service("realtime-dynamic-pricing-'"$ENV"'-demand-counter")' \
  --query "TraceSummaries[].[Id, Duration]" --output table
```

Open one with `batch-get-traces` (above) or in the console: the timeline shows `http post /events`,
the publish span, `Kinesis.PutRecords` and, a moment later, the demand-counter with its DynamoDB
transaction.

### Check the CloudWatch agent on the API instance

```bash
INSTANCE_ID=$(aws cloudformation describe-stacks --stack-name "realtime-dynamic-pricing-${ENV}" \
  --query "Stacks[0].Outputs[?OutputKey=='ApiInstanceId'].OutputValue" --output text)
COMMAND_ID=$(aws ssm send-command --instance-ids "$INSTANCE_ID" \
  --document-name AWS-RunShellScript \
  --parameters 'commands=["/opt/aws/amazon-cloudwatch-agent/bin/amazon-cloudwatch-agent-ctl -a status","tail -n 20 /opt/aws/amazon-cloudwatch-agent/logs/amazon-cloudwatch-agent.log"]' \
  --query "Command.CommandId" --output text)
sleep 3
aws ssm get-command-invocation --command-id "$COMMAND_ID" --instance-id "$INSTANCE_ID" \
  --query "StandardOutputContent" --output text
```

### Only the failed pricing runs

```bash
aws xray get-trace-summaries \
  --start-time "$(( $(date +%s) - 3600 ))" \
  --end-time "$(date +%s)" \
  --filter-expression 'service("realtime-dynamic-pricing-'"$ENV"'-pricing") AND fault' \
  --query "TraceSummaries[].[Id, Duration]" --output table
```

## Web firewall

The web ACL `realtime-dynamic-pricing-$ENV-api` sits in front of the API load balancer (ADR 0017).
What it is, every rule, what it protects against and how to test it:
[docs/waf/waf_en.md](waf/waf_en.md) ([PL](waf/waf_pl.md)).

```bash
./scripts/check-rate-limits.sh "$ENV"        # managed rules (403), per-client limit (429, Retry-After)
./scripts/check-rate-limits.sh "$ENV" waf    # also the limit per address: blocks YOUR address for 5-10 minutes
```

```bash
export WEB_ACL_NAME="realtime-dynamic-pricing-$ENV-api"
export WEB_ACL_ID=$(aws wafv2 list-web-acls --scope REGIONAL \
  --query "WebACLs[?Name=='$WEB_ACL_NAME'].Id" --output text)
```

### Show the rules and their order

```bash
aws wafv2 get-web-acl --scope REGIONAL --name "$WEB_ACL_NAME" --id "$WEB_ACL_ID" \
  --query "WebACL.Rules[].[Priority, Name, Statement.RateBasedStatement.Limit]" --output table
```

### Which addresses the rate limit blocks right now

```bash
aws wafv2 get-rate-based-statement-managed-keys --scope REGIONAL \
  --web-acl-name "$WEB_ACL_NAME" --web-acl-id "$WEB_ACL_ID" --rule-name rate-limit-per-ip
```

### Sampled requests: what was blocked, by which rule

Up to 100 requests of the last 3 hours that matched a rule (free, no request logging needed):

```bash
for rule in rate-limit-per-ip aws-ip-reputation aws-known-bad-inputs aws-common; do
  echo "== $rule"
  aws wafv2 get-sampled-requests --scope REGIONAL \
    --web-acl-arn "$(aws wafv2 get-web-acl --scope REGIONAL --name "$WEB_ACL_NAME" --id "$WEB_ACL_ID" --query WebACL.ARN --output text)" \
    --rule-metric-name "$rule" \
    --time-window StartTime=$(( $(date +%s) - 3 * 3600 )),EndTime=$(date +%s) \
    --max-items 100 \
    --query "SampledRequests[].[Action, Request.ClientIP, Request.Method, Request.URI, RuleNameWithinRuleGroup]" \
    --output table
done
```

### Requests allowed and blocked in the last hour

```bash
for metric in AllowedRequests BlockedRequests; do
  aws cloudwatch get-metric-statistics --namespace AWS/WAFV2 --metric-name "$metric" \
    --dimensions Name=WebACL,Value="$WEB_ACL_NAME" Name=Region,Value="$AWS_REGION" Name=Rule,Value=ALL \
    --start-time "$(date -u -v-1H +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -d '-1 hour' +%Y-%m-%dT%H:%M:%SZ)" \
    --end-time "$(date -u +%Y-%m-%dT%H:%M:%SZ)" --period 3600 --statistics Sum \
    --query "[Label, Datapoints[0].Sum]" --output text
done
```

### Per-client limit of the API

Warnings in the API log, one per client and minute at most. In a shell on the instance (see
[Open a shell on the instance](#open-a-shell-on-the-instance-session-manager)):

```bash
sudo journalctl -u dynamic-pricing-api -o cat --since "-1h" | grep "Rate limit exceeded"
```

## API authentication (Cognito)

Every API call except `/actuator/health`, `/actuator/info` and the OpenAPI document needs an
access token of a Cognito app client (OAuth2 client credentials, ADR 0012): `products.read` for
`GET /products/**`, `events.write` for `POST /events`. A token is valid for 60 minutes and costs
about $0.00225, so fetch one and reuse it.

### Check tokens and the API end to end

```bash
./scripts/check-auth.sh "$ENV"
```

Fetches a token for every app client and checks its claims, then calls the API without a token,
with a forged one and with a real one. Prints no token and no secret.

### A token for curl in this shell

```bash
source scripts/lib/common.sh && load_environment "$ENV"
load_client_credentials traffic-generator && TOKEN=$(fetch_access_token) && unset CLIENT_SECRET
api() { printf 'header = "Authorization: Bearer %s"\n' "$TOKEN" | curl -s --config - "$@"; }
api "$API_URL/products" | jq length
jwt_claims "$TOKEN" | jq '{client_id, scope, exp: (.exp | todate)}'
```

`api` is `curl -s` with the token, passed through stdin so it does not show in the process list.
The examples below use it. After an hour, run the second line again.

### App clients and secrets

```bash
aws cloudformation describe-stacks --stack-name "$STACK" \
  --query "Stacks[0].Outputs[?contains(OutputKey, 'Client') || OutputKey=='TokenUrl' || OutputKey=='IssuerUri']" --output table
aws cognito-idp list-user-pool-clients --user-pool-id "$(aws cloudformation describe-stacks --stack-name "$STACK" \
  --query "Stacks[0].Outputs[?OutputKey=='UserPoolId'].OutputValue" --output text)" --output table
```

Secrets are never stack outputs. The scripts read them with `aws cognito-idp
describe-user-pool-client` when needed and keep them in memory only.

### IntelliJ HTTP client

```bash
./scripts/http-client-env.sh "$ENV"
```

Writes `api/http/http-client.private.env.json` (git-ignored, `chmod 600`) with the token URL and
the traffic-generator client. The requests in `api/http/*.http` use
`{{$auth.token("cognito")}}`; IntelliJ fetches the token once and reuses it. Run the script
again after the environment was recreated.

### Postman

```bash
./scripts/postman-env.sh "$ENV"
```

Writes `api/postman/$ENV.private.postman_environment.json` (git-ignored, `chmod 600`). In
Postman: Import the collection `api/postman/dynamic-pricing.postman_collection.json` and the
environment file, select the environment, delete the file. Folder **1. Auth (Cognito)** gets
the token and saves it as `accessToken`; folders **2. Products**, **3. Events** and
**4. Health** call the API with it. A request without a valid token stops with a message
instead of a 401. Step by step: [how-to.md](how-to.md#call-the-api-from-postman).

`api/postman/example.postman_environment.json` shows which variables the environment holds,
with placeholders only. It is a reference: the real file always comes from `postman-env.sh`,
because the URLs and the client id change with every deploy and the secret must never be in
the repository. To fill it by hand instead: `ApiUrl` and `TokenUrl` are outputs of the
`realtime-dynamic-pricing-<env>` stack, the client id and secret are in Cognito, user pool
`realtime-dynamic-pricing-<env>`, app client `traffic-generator`.

## Traffic generator

`traffic/generate.py` simulates shoppers through the API: Zipf-like popularity, related
products of the same category, about 8 % of sessions add to cart and 2 % order. Standard
library only, any Python 3.9+.

```bash
python3 traffic/generate.py --dry-run --duration 1                      # sample events, sends nothing
./scripts/generate-traffic.sh "$ENV" --duration 20                      # 60 sessions per minute
./scripts/generate-traffic.sh "$ENV" --sessions-per-minute 120 --hot-product p-007 --duration 20
./scripts/generate-traffic.sh "$ENV" --bot-product p-019 --duration 10                        # bot, one session
./scripts/generate-traffic.sh "$ENV" --bot-product p-019 --bot-rotate-sessions --duration 10  # bot, new session per view
```

`generate-traffic.sh` runs the generator as the `traffic-generator` app client: it passes the
API URL as `--api-url` and the token URL, client id and secret as environment variables of the
one Python process. The generator fetches one token, reuses it until five minutes before it
expires, fetches a new one once after a `401`, and prints `Access tokens fetched` at the end.

One line per minute: sessions, events by type, requests, retries, rejected events, the top three
products and, with `--hot-product`, its current price. `--hot-share` (default 0.3) is the share
of sessions that land on the hot product, `--seed` fixes the popularity ranking, `--duration 0`
runs until Ctrl+C.

**Bot mode** adds fake demand next to the shoppers: `--bot-product <id>` sends `--bot-rate` views
a minute (default 300) of one product, no carts and no orders. The minute line shows `bot views`
and the bot product's price. From one session the demand-counter counts one view per
15 minutes (`repeatSessionSignals` in its logs) and nothing happens. With
`--bot-rotate-sessions` every view has a new session: the views count, the pricing logs
`Price rise held`, the price stays, and within a few minutes the `demand-spike` and
`demand-anomalies-held` alarms email (see [the runbook](deployment.md#what-to-do-when-an-alarm-fires)).

Watch the effect in a second terminal (with `api` from [A token for curl](#a-token-for-curl-in-this-shell)):

```bash
while true; do api "$API_URL/products/trending?limit=5" | jq -c '.[] | {productId, demandScore, currentPrice}'; sleep 30; done
```

Tests: `python3 -m unittest discover -s traffic -v` (also part of `scripts/check.sh`).

## Demo UI

```bash
(cd ui && npm install)          # once
./scripts/run-ui.sh "$ENV"      # http://localhost:5173
```

The page calls `/api/...` on the Vite dev server. A small proxy there (`ui/dev-server/apiProxy.ts`)
adds the access token of the `demo-ui` app client and forwards only the calls the page makes
(`GET /products...`, `POST /events`). The browser never sees the secret or the token, the dev
server listens on localhost only and refuses requests from other origins. Started with plain
`npm run dev`, the page loads but every API call answers `503`.

## Java build

The root `pom.xml` aggregates every Java module: `pricing-core`, `lambdas/demand-counter`,
`lambdas/pricing`, `lambdas/api-probe` and `api`. It is also the parent of the plain Java modules, so their Java,
dependency and plugin versions live in one place. The API inherits from Spring Boot instead.

### Build and test everything

```bash
./mvnw verify
```

Runs from the repository root, module by module, and ends with a `Reactor Summary`.

### One module and the modules it needs

```bash
./mvnw verify -pl pricing-core
./mvnw verify -pl lambdas/demand-counter -am   # -am also builds the modules it depends on
./mvnw verify -pl lambdas/pricing -am          # pricing-core first, then the pricing Lambda
./mvnw verify -pl lambdas/api-probe
```

### Coverage of the pricing rules

`pricing-core` fails the build when a line or branch is not covered by a test (JaCoCo).
The report is in `pricing-core/target/site/jacoco/index.html`:

```bash
open pricing-core/target/site/jacoco/index.html
```

## Spring Boot API

All commands run from `api/`.

### Build and run the tests

```bash
./mvnw verify
```

Compiles, runs unit tests and builds `target/dynamic-pricing-api-<version>.jar`.

### Run locally against np

```bash
./mvnw spring-boot:run
```

Uses your local AWS credentials (the same as the AWS CLI) and reads
`realtime-dynamic-pricing-np-products` and `realtime-dynamic-pricing-np-events`. It accepts the
access tokens of the np user pool, whose issuer it reads from SSM on the first request; set
`COGNITO_ISSUER_URI` to skip the SSM call. Get a token as in
[A token for curl](#a-token-for-curl-in-this-shell). The startup
log shows what it targets:

```
Version: 0.8.0-SNAPSHOT | Environment: np | Tables: realtime-dynamic-pricing-np-products, realtime-dynamic-pricing-np-demand, realtime-dynamic-pricing-np-price-history | Events stream: realtime-dynamic-pricing-np-events | region: eu-west-2 | CORS: http://localhost:5173 | Token issuer: SSM /realtime-dynamic-pricing/np/auth/issuer-uri (read on the first request)
```

### Override configuration with environment variables

| Variable | Default | Meaning |
|---|---|---|
| `APP_ENVIRONMENT` | `np` | Environment code; selects the table and stream names and `environments/<env>.yml` |
| `AWS_REGION` | `eu-west-2` | Region of the table and stream |
| `PRODUCTS_TABLE_NAME` | `realtime-dynamic-pricing-<env>-products` | Explicit table name |
| `EVENTS_STREAM_NAME` | `realtime-dynamic-pricing-<env>-events` | Explicit stream name |
| `CORS_ALLOWED_ORIGINS` | from `environments/<env>.yml` | Browser origins allowed to call the API, comma-separated |
| `COGNITO_ISSUER_URI` | read from SSM `/realtime-dynamic-pricing/<env>/auth/issuer-uri` | Issuer of the accepted access tokens |

```bash
APP_ENVIRONMENT=pr ./mvnw spring-boot:run
```

### Call the endpoints

`api` is curl with an access token, see [A token for curl](#a-token-for-curl-in-this-shell).

```bash
api localhost:8080/products | jq length                 # 30
api localhost:8080/products/p-001 | jq                  # one product
api localhost:8080/products/trending | jq               # highest demand score first
api "localhost:8080/products/p-005/demand?minutes=15" | jq -c '.minutes[] | [.minute, .score]'
api -i localhost:8080/products/p-999                    # 404, application/problem+json
curl -s localhost:8080/actuator/health                      # {"status":"UP",...}
```

### Send shopper events

The body is a JSON array of 1 to 500 events. `uuidgen` creates the event id, which the client
owns: resending the same event keeps the id, so consumers can skip the duplicate.

```bash
api -X POST localhost:8080/events -H 'Content-Type: application/json' -d "[
  {\"eventId\": \"$(uuidgen)\", \"type\": \"view\", \"productId\": \"p-007\",
   \"sessionId\": \"s-curl\", \"occurredAt\": \"$(date -u +%Y-%m-%dT%H:%M:%SZ)\"}
]"
```

Responses: `202` with `{"requested":1,"succeeded":1,"failed":0,"retried":0}` when every event is
in the stream, `400` with a problem detail for an invalid batch, `503` when some events were
still rejected after retries (resend the whole batch).

For a burst of many events against a deployed environment, use `./scripts/send-events.sh`
(see [Pricing Lambda](#send-a-burst-of-demand)).

The same requests are in `api/http/products.http` and `api/http/events.http` for the IntelliJ
HTTP client (environment `local`, after `./scripts/http-client-env.sh np`).

## API contract (OpenAPI)

The contract a shop integrates against is `docs/api/openapi.yaml`. springdoc builds it from the
controllers; `OpenApiContractTest` fails when the code and the committed file differ, so every
contract change shows up as a diff of that file.

### Read the contract from a running API

```bash
curl -s localhost:8080/v3/api-docs.yaml | head -20
curl -s "$API_URL/v3/api-docs.yaml" | diff - docs/api/openapi.yaml && echo "np serves the committed contract"
```

Swagger UI, to read and try the endpoints in a browser: `http://localhost:8080/swagger-ui.html`
locally, `$API_URL/swagger-ui.html` on np (switched off in pr). Calls from Swagger UI need a
token: paste one under **Authorize** (`echo "$TOKEN"`); it stays in that browser tab only.

### Update the contract after an API change

```bash
./scripts/update-openapi-contract.sh
git diff docs/api/openapi.yaml
```

The script runs `./mvnw -pl api test -Dtest=OpenApiContractTest -DupdateContract=true` and
prints whether the contract changed.

Read the diff before committing: a removed or renamed field, a new required field or a narrower
range breaks existing clients and needs a new major contract version (`OpenApiConfig`).

## API on EC2

The API runs on an EC2 instance (Amazon Linux 2023, Java 21) as the systemd service
`dynamic-pricing-api`, under the unprivileged user `pricingapi`. Clients reach it through the
HTTPS load balancer; port 8080 is open only to the load balancer and the probe. There is no
SSH: shell access and commands go through AWS Systems Manager (SSM).

```bash
export API_URL=$(aws cloudformation describe-stacks --stack-name "$STACK" \
  --query "Stacks[0].Outputs[?OutputKey=='ApiUrl'].OutputValue" --output text)
export INSTANCE_ID=$(aws cloudformation describe-stacks --stack-name "$STACK" \
  --query "Stacks[0].Outputs[?OutputKey=='ApiInstanceId'].OutputValue" --output text)
```

### Call the API on EC2

`api` is curl with an access token, see [A token for curl](#a-token-for-curl-in-this-shell).

```bash
curl -s "$API_URL/actuator/health"
api "$API_URL/products" | jq length
api "$API_URL/products/p-001" | jq
api "$API_URL/products/trending" | jq
api "$API_URL/products/p-005/demand?minutes=15" | jq -c '.minutes[] | [.minute, .views, .carts, .orders, .score]'
api "$API_URL/products/p-005/price-history?hours=2" | jq
curl -s "$API_URL/v3/api-docs.yaml" | head -20
```

`/demand` returns every minute of the range, oldest first, quiet minutes as zeros, so a chart
can draw it as is. `minutes` is 1 to 120 (default 60), because the demand table keeps 2 hours.
`/price-history` returns base price, current price and the changes since `hours` ago, oldest
first. `hours` is 1 to 168 (default 24), because the price-history table keeps 7 days.

For the IntelliJ HTTP client run `./scripts/http-client-env.sh np` and pick the environment `np`.

### Check HTTPS and who may connect

```bash
./scripts/check-tls.sh "$ENV"
```

Health over HTTPS, the ACM certificate, TLS 1.1 refused and 1.2/1.3 accepted, nothing on plain
HTTP (port 80 of the hostname, port 8080 of the instance), the address range the load
balancer admits, and the web firewall with its rate limit. Run it from an admitted address. By hand:

```bash
HOST=${API_URL#https://}
echo | openssl s_client -connect "$HOST:443" -servername "$HOST" 2>/dev/null \
  | openssl x509 -noout -subject -issuer -enddate
curl -sv -o /dev/null "$API_URL/actuator/health" 2>&1 | grep "SSL connection"
```

### Check CORS (browser access)

A browser asks first with an `OPTIONS` request (preflight). An allowed origin gets
`Access-Control-Allow-Origin` back, any other origin gets `403`.

```bash
curl -s -o /dev/null -D - -X OPTIONS "$API_URL/products" \
  -H 'Origin: http://localhost:5173' -H 'Access-Control-Request-Method: GET' | grep -i -E '^HTTP|access-control'
curl -s -o /dev/null -w "%{http_code}\n" -X OPTIONS "$API_URL/products" \
  -H 'Origin: https://evil.example' -H 'Access-Control-Request-Method: GET'     # 403
```

Allowed origins per environment are in `api/src/main/resources/environments/<env>.yml`
(`np`: the demo UI on `http://localhost:5173`, `pr`: the shop's domain). Changing them needs a
new jar, so `./scripts/deploy.sh <env>`. curl, scripts and a shop's backend are not affected by
CORS at all.

### Open a shell on the instance (Session Manager)

Requires the Session Manager plugin for the AWS CLI, once:
`brew install --cask session-manager-plugin`. Alternatively: EC2 console, the instance,
Connect, Session Manager.

```bash
aws ssm start-session --target "$INSTANCE_ID"
```

### On the instance

Service status:

```bash
sudo systemctl status dynamic-pricing-api
```

Application logs (`-o cat` prints the log lines without the journal prefix, `-f` follows):

```bash
sudo journalctl -u dynamic-pricing-api -o cat --no-pager | grep "Environment:"
sudo journalctl -u dynamic-pricing-api -o cat -f
```

First-boot log of the user data script (installation, health check, `cfn-signal`):

```bash
sudo tail -50 /var/log/cloud-init-output.log
```

User running the JVM (should be `pricingapi`, not root):

```bash
ps -o user,pid,cmd -C java
```

Restart the service; it downloads the current jar from S3 before starting:

```bash
sudo systemctl restart dynamic-pricing-api
```

### Run a command without opening a shell (SSM Run Command)

The same mechanism `deploy.sh` uses to restart the API after uploading a new jar.

```bash
COMMAND_ID=$(aws ssm send-command \
  --instance-ids "$INSTANCE_ID" \
  --document-name AWS-RunShellScript \
  --parameters 'commands=["systemctl is-active dynamic-pricing-api"]' \
  --query "Command.CommandId" --output text)

aws ssm wait command-executed --command-id "$COMMAND_ID" --instance-id "$INSTANCE_ID"

aws ssm get-command-invocation --command-id "$COMMAND_ID" --instance-id "$INSTANCE_ID" \
  --query "StandardOutputContent" --output text
```

## Script checks

### Run every check before a push

```bash
./scripts/check.sh
```

Runs `./mvnw verify` (all modules, all tests, the API contract), `bash -n`, `shellcheck` and
`cfn-lint`, and lists the failures at the end. A check whose tool is not installed is skipped
with a warning.

### Syntax check and lint

```bash
bash -n scripts/*.sh scripts/lib/common.sh
(cd scripts && shellcheck -x *.sh lib/common.sh)
```

`bash -n` parses without running. `shellcheck -x` follows the sourced `lib/common.sh`, so run it
from `scripts/`. Install with `brew install shellcheck`.
