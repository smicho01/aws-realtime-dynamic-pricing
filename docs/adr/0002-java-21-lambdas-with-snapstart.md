# 0002. Java 21 Lambdas with SnapStart

Status: Accepted, 2026-12-09

## Context

Two Lambda functions are needed (see 0003). The pricing rules are the core of the system and
deserve thorough unit tests. The reference project used Python Lambdas, which are simpler to
package and start faster.

## Decision

Both Lambdas are Java 21 on arm64 with SnapStart, published as versions behind an alias `live`.
The pricing rules live in a plain Java module, `pricing-core`, without AWS dependencies, with
100 % line and branch coverage enforced by JaCoCo.

## Consequences

- One language for the API, the rules and the Lambdas; the rules are shared code, not copies.
- SnapStart turns a multi-second cold start into a restore of about half a second. The first
  invocation after a restore is still slow (5 s measured) because classes load lazily; priming
  in a CRaC hook is a possible later improvement.
- Every code change must publish a new version: the stack derives `AWS::Lambda::Version` from the
  jar's SHA-256, so a new jar means a new version and the alias moves.
- Jars are larger and the build is longer than for Python. Both run within the free tier at
  this volume, so cost is not a difference.
