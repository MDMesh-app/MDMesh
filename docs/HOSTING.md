# Choose how phones reach it

<sub>[← README](../README.md) · [What is MDMesh](WHAT_IS_MDMESH.md) · [Install](INSTALL.md) · **How phones reach it** · [First sign-in](FIRST_SIGN_IN.md) · [Enroll a device](ENROLL.md)</sub>

Your phones need one HTTPS address for the server. The Docker installers ask which of three ways to use, and set it up:

```text
How will your phones reach MDMesh?
  1) Cloudflare Tunnel       easiest: no ports to open (domain on Cloudflare)
  2) Your own domain         MDMesh gets its own HTTPS (ports 80/443 must reach this machine)
  3) Behind your own proxy   your nginx/Apache/Caddy/Traefik does HTTPS; MDMesh listens on 127.0.0.1:8080
```

| Your situation | Pick |
|---|---|
| Your domain is on Cloudflare, and you'd rather open no ports | [1 Cloudflare Tunnel](#cloudflare-tunnel) |
| A domain points at this machine, and ports 80/443 are free | [2 Your own domain](#your-own-domain) |
| A web server already does HTTPS here, so ports 80/443 are taken | [3 Behind your own proxy](#behind-your-own-proxy) |

If something on the machine already listens on port 80 or 443, the question says so. That is usually a web server of
yours, and 3 is the mode for it.

A [native install](INSTALL.md#without-docker) always runs behind your own proxy, so it doesn't ask.

## Cloudflare Tunnel

No open ports, and Cloudflare manages TLS. You need a domain in a Cloudflare account.

1. Create a tunnel (Zero Trust → Networks → Tunnels).
2. Route its public hostname to `http://caddy:80`.
3. Paste the tunnel token when the installer asks.

MDMesh runs `cloudflared` for you. In `.env`, this mode is `COMPOSE_PROFILES=cloudflare`.

## Your own domain

1. Point the domain's DNS at this machine.
2. Open ports 80 and 443.
3. When the installer asks, give it an email for the certificate notices, or none.

MDMesh's edge, Caddy, gets a Let's Encrypt certificate and answers on both ports. In `.env`, this mode is
`COMPOSE_FILE=docker-compose.yml:docker-compose.domain.yml`.

## Behind your own proxy

For a machine where nginx, Apache, Caddy or Traefik already does HTTPS for other sites. Your proxy keeps ports 80/443
and its certificate, and forwards one hostname to MDMesh, which listens on `127.0.0.1:8080`.

[Put MDMesh behind your own proxy](PROXY.md#put-mdmesh-behind-your-own-proxy) covers the three questions this mode
asks, and has ready configurations for each of those proxies.

## What stays the same

In every mode, MDMesh's edge (Caddy) is in front of the server. It serves the console, routes the API, the agent's wake
socket and the recovery page, and adds the security headers. Postgres and the server publish no host ports.

Updates, rollbacks and `setup.sh` re-runs keep the mode. To change it later, see
[Changing the hosting mode](PROXY.md#changing-the-hosting-mode). To add an IP allowlist, an extra header or a redirect,
see [Your own edge rules](PROXY.md#your-own-edge-rules).

**Next:** [First sign-in](FIRST_SIGN_IN.md)
