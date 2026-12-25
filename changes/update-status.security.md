Signed-out visitors no longer see the updater's errors, rollback state or missed releases: `/update/status` and
`/recovery` show them only to signed-in users or with the recovery token. Scripts that read `/update/status` without a
session send the token in an `X-Recovery-Token` header.
