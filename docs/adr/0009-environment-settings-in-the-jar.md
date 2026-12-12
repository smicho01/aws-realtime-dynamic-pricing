# 0009. Environment settings in the jar, not in EC2 user data

Status: Accepted, 2026-12-12

## Context

The API needs settings that differ per environment: table and stream names, and the browser
origins allowed by CORS. The obvious place is environment variables in the systemd unit,
written by the stack's EC2 user data. But user data runs only on the first boot: a changed
value updates the stack and silently never reaches a running instance.

## Decision

The only variable set by the instance is `APP_ENVIRONMENT`. Names follow the naming convention
`realtime-dynamic-pricing-<env>-<resource>` as defaults in `application.yml`; other settings live
in `api/src/main/resources/environments/<env>.yml`, imported by `APP_ENVIRONMENT`. Every value
can still be overridden with an environment variable, for local runs.

## Consequences

- A settings change is a code change: reviewed, tested, and delivered by the normal deploy,
  which uploads the jar and restarts the service.
- An unknown environment fails at startup instead of running with wrong settings.
- Secrets do not belong in the jar. The API key for `pr` (step 14d) will be read from SSM
  Parameter Store at startup instead.
