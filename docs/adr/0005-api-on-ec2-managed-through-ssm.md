# 0005. API on EC2, managed through Systems Manager

Status: Accepted, 2026-12-08. Network access amended by 0016 (HTTPS through a load balancer).

## Context

The Spring Boot API needs a host. The reference project ran its API on EC2 with Systems Manager
for access, and that setup already worked.

## Decision

One `t3.small` instance per environment runs the jar as a systemd service under an unprivileged
user. Port 8080 is open only to the deployer's IP. There is no SSH: shell access and restarts go
through SSM Session Manager and Run Command. The jar is downloaded from the artifacts bucket on
every start, so a restart deploys a new version.

## Consequences

- Simple and cheap, and the whole JVM is visible for learning.
- One instance is a single point of failure, and there is no HTTPS or load balancer. Fargate,
  or Lambda behind API Gateway, is the upgrade for production.
- Instance user data runs only on the first boot, which limits what the stack can change on a
  running instance (see 0009).
