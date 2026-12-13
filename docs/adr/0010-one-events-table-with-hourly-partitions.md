# 0010. One events table in the data lake, hourly partitions with projection

Status: Accepted, 2026-12-13

## Context

Every event of the stream should be queryable with SQL over weeks: views, carts, orders and
price changes, to answer questions such as "why did the price change at 14:32". The stream
carries four types with different fields. Firehose writes records to S3 as they arrive; Athena
reads them through a Glue table. Athena charges per data scanned, and with partition
projection it looks for one S3 folder per projected partition. A `year/month/day/hour` layout
with integer projection over ten years means about 89,000 folders for a query without a filter.

## Decision

- One Glue table `events` for all types. Its columns are the union of both schemas; the
  columns of the other type are null. The type is a column, not a folder, so Firehose needs no
  dynamic partitioning (charged per GB) and a query over several types reads one table.
- One partition `dt` per hour of arrival in Firehose (UTC), `events/dt=yyyy-MM-dd-HH/`, with
  date-type projection whose range is the retention (`NOW-<EventsRetentionDays>DAYS,NOW`). A
  query without a filter checks 720 hours in np, not tens of thousands of folders.
- Newline-delimited JSON, gzip compressed, schema on read with the OpenX JSON SerDe.
  Timestamps stay ISO-8601 strings, exactly as in the events.
- Every producer ends each record with a newline; Firehose writes records unchanged.

## Consequences

- A new event type or field needs only a new nullable column; old files stay valid.
- `dt` is the arrival time, not the event time. Events sent late land in a later hour; queries
  filter on `dt` for cost and on the event time for meaning.
- JSON scans more bytes than a columnar format. At demo volumes this is a fraction of a cent;
  Parquet through Firehose record format conversion, or Iceberg tables, are listed as later
  upgrades in the plan.
