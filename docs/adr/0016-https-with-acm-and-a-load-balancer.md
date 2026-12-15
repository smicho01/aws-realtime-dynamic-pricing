# 0016. HTTPS with an ACM certificate on a load balancer, under the project's own domain

Status: Accepted, 2026-12-15

## Context

Until step 23 the API spoke plain HTTP on port 8080 of a public IP that changed with every
instance. A bearer token could be read on the way, and no real shop can integrate with a bare
address that moves. The API must be ready for a real shop, not only for a demo.

Options considered:

- **Self-signed certificate on the instance, pinned by clients.** Free and end to end, but the
  private key sits on EC2, where anyone with shell access through SSM could copy it, and every
  shop would have to pin our certificate. Rejected.
- **Caddy with Let's Encrypt on the instance.** A trusted certificate for free, but again a
  private key on the instance, ports 80 and 443 open to the world for the ACME challenge, and a
  dependency on third-party rate limits at every deploy. Rejected.
- **CloudFront in front of the instance.** Free tier and DDoS protection, but the hop from
  CloudFront to the instance stays plain HTTP unless the instance moves to a private subnet
  (VPC origins), which then needs a NAT gateway or interface endpoints. More moving parts and
  slower deploys. Rejected for now.
- **API Gateway with a custom domain.** Pay per request, but a private path to EC2 needs a VPC
  link, and HTTP APIs have no web firewall. Rejected.
- **ACM certificate on an Application Load Balancer.** Chosen.

## Decision

- The project's domain delegates one subdomain to a Route 53 public hosted zone in the bootstrap
  stack (`DNS_ZONE_NAME`, step 23a). Only NS records at the registrar; the rest of the domain
  stays where it is.
- Every environment gets `api.<environment>.<zone>` with a public ACM certificate, validated by
  a DNS record that CloudFormation writes into the zone. ACM creates and holds the private key:
  it cannot be exported or read by anyone, and the certificate renews itself.
- An internet-facing Application Load Balancer terminates TLS with the policy AWS recommends,
  `ELBSecurityPolicy-TLS13-1-2-Res-PQ-2025-09`: TLS 1.3 and 1.2 only, AES-GCM only, hybrid
  post-quantum key exchange for TLS 1.3 clients. Port 80 is not open at all, so a client
  configured with `http://` fails instead of sending its token in clear text first.
- The load balancer accepts 443 only from `ApiAllowedCidr` (the deployer in `np`, the shop's
  range or the world behind a web firewall in `pr`). The instance has no inbound rule for the
  internet any more: port 8080 is open only to the load balancer and the probe, by security
  group.
- Clients refuse a plain `http://` API URL unless it points at localhost (traffic generator,
  demo UI proxy), so a token never leaves the machine unencrypted by mistake.
- The API reads `X-Forwarded-For` and `X-Forwarded-Proto` only from private addresses (Tomcat's
  remote IP valve), so logs and later limits see the real client address.

## Consequences

- No private key on any machine we run, a stable hostname for shops, and a trusted
  certificate without any client configuration.
- About 0.025 USD an hour for the load balancer plus two public IPv4 addresses, charged only
  while the environment exists, and 0.50 USD a month for the zone. The domain itself is paid
  at its registrar.
- The hop from the load balancer to the instance is HTTP inside the VPC, the usual pattern
  for a load balancer in front of private targets. Re-encrypting it would need a certificate
  on the instance again; the target group protocol can change to HTTPS if a stricter rule ever
  requires it.
- A deploy waits a minute or two for the certificate; destroy removes the load balancer, the
  certificate and both DNS records with the environment.
- The load balancer is also the way to a second instance or Fargate later (ADR 0005), and the
  place where a web firewall attaches (step 23c).
