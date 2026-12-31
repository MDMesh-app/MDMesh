Authentication: added Auth v2 (`authVersion: 2`, advertised on `/rest/public/auth/options`) so the console and API
clients send raw TLS-protected passwords instead of client-side MD5 hashes. Existing accounts upgrade transparently to
salted `v2:` bcrypt-SHA256 hashes on their first Auth v2 sign-in with no schema migration; once an account has upgraded,
any JWT/API script signing in as it should send `"authVersion": 2` with the raw password.
