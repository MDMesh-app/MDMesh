# ADR 0010 — Auth v2: retiring client-side MD5 password pre-hashing

**Status:** Accepted (2026-12-26)

## Context

Inherited Headwind MDM authentication (Auth v1) hashed passwords client-side with unsalted MD5 (`UPPER(MD5(password))`)
before sending them to the server. Although v0.5.0 replaced salted SHA-1 storage with per-user salted bcrypt
(`$2a$11$...`), the server could only hash the client-supplied MD5 (`bcrypt(UPPER(MD5(password)))`):

- Client-side MD5 acts as a password-equivalent token on the wire and in browser/API tooling, while adding no
  transport confidentiality beyond TLS.
- Hashing over MD5 inherits MD5's weaknesses and forces the admin console to bundle `spark-md5`.
- Existing deployments have stored hashes in two legacy formats (`SHA-1(UPPER(MD5(raw)) + PASS_SALT)` from <=0.4.x /
  installer seeds, and `$2a$11$...` over `UPPER(MD5(raw))` from 0.5.0–0.7.0), and third-party JWT/API scripts still
  send MD5 passwords.

## Decision

Introduce **Auth v2** with additive negotiation, a self-describing `v2:` storage format, and zero-downtime transparent
upgrade in one canonical owner (`com.hmdm.util.PasswordUtil`):

### 1. Wire contract (additive, negotiated)

- `GET /rest/public/auth/options` advertises `"authVersion": 2`. Servers prior to Auth v2 omit the field.
- Request DTOs carrying passwords (`UserCredentials`, `CurrentPassword`, `User`, `Customer`) accept an optional
  write-only integer `authVersion`:
  - `authVersion: 2`: `password`, `oldPassword`, and `newPassword` carry the raw TLS-protected UTF-8 password
    (non-empty, up to 1024 characters).
  - Omitted or `1` (legacy v1): password fields carry 32-character hex `MD5(password)`.
  - Any other value is rejected in constant time (never silently interpreted as v1 or v2).
- Every password-checking or password-writing route (`AuthResource`, `JWTAuthResource`, `PasswordResetResource`,
  `UserResource`, `CustomerResource`, `CurrentPasswordCheck`) delegates validation, hashing, verification, and upgrade
  decisions to `PasswordUtil`. Audit-log scrubbing (`AuditBody`) already masks `password`, `oldPassword`, and
  `newPassword` regardless of wire format.

### 2. Storage format (zero schema migration)

- `users.password` is already `varchar(100)` (changeset `26.11.16-users-password-bcrypt`).
- Auth v2 hashes are stored as:

  ```text
  v2:$2a$11$<53-char bcrypt salt and hash>
  ```

  computed as `v2:` + `bcrypt(Base64(SHA-256(UTF-8(raw))), cost=11)` (63 characters total, fitting `varchar(100)` with
  no Liquibase migration). Pre-hashing with SHA-256 eliminates bcrypt's 72-byte truncation and NUL-byte quirks while
  keeping standard bcrypt verification.
- Format prefixes are mutually exclusive: `v2:` (Auth v2), `$2` (v1 bcrypt over MD5), 40 hex chars (legacy SHA-1),
  `!unset` (disabled).

### 3. Verification and transparent upgrade

- **Auth v2 login / current-password check (`authVersion: 2`):**
  - Against a `v2:` row: verified directly against `SHA-256(raw)` + bcrypt; **never falls back to MD5**. Rehashes only
    if the stored bcrypt cost is below `PasswordUtil.BCRYPT_COST`.
  - Against a v1 bcrypt or legacy SHA-1 row: server computes `UPPER(MD5(raw))` once to verify; on success, immediately
    re-hashes `raw` as `v2:` and atomically replaces the row with compare-and-swap
    (`UPDATE users SET password = #{newHash} WHERE id = #{id} AND password = #{oldHash}`). Sessions, JWTs, and reset
    tokens stay untouched; a wrong password never writes.
- **Auth v1 login / current-password check (`authVersion` omitted or `1`):**
  - Continues to verify against v1 bcrypt and legacy SHA-1 rows (still upgrading legacy SHA-1 to v1 bcrypt).
  - Against a `v2:` row: fails in constant time (one dummy bcrypt check), because the raw password cannot be recovered
    from an MD5 digest.
- **Timing invariance:** every verification path — matched, wrong password, unknown login, malformed hash, unsupported
  `authVersion`, or v1-against-v2 — executes one bcrypt verification.

### 4. Admin console and deprecation path

- The console (`web/`) reads `authVersion` from `GET /rest/public/auth/options` (defaulting to Auth v2 when shipped
  with the server, and falling back to v1 MD5 only if an older server omits `authVersion`). Against Auth v2 servers,
  the console never computes or transmits MD5.
- **Deprecation of legacy MD5 JWT/API clients:** un-upgraded accounts keep working with v1 MD5 callers so existing
  automation does not break on upgrade. Once an account is created, reset, or signed in via Auth v2 (stored as `v2:`),
  API/JWT clients for that account must send `"authVersion": 2` with the raw password over TLS. After one release
  cycle, the console's v1 fallback (`spark-md5`) and legacy v1 wire acceptance can be retired in a follow-up release.

## Consequences

- Browser sessions and Auth v2 API clients no longer compute or transmit password-equivalent MD5 hashes.
- Passwords up to 1024 UTF-8 characters are hashed with full entropy (no 72-byte bcrypt truncation).
- Zero downtime and zero schema migration on upgrade; existing accounts migrate transparently on their first Auth v2
  sign-in.
- Operators running custom scripts against `/rest/public/jwt/login` or `/rest/private/users` for an account that also
  signs in through the console need to update those scripts to send `"authVersion": 2` with the raw password.
