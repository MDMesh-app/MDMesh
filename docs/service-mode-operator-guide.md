# Service Mode Operator Guide (Draft)

**Status:** Draft. See [Upgrade and recovery](UPGRADING.md#recovery-and-rollback) for deployment guidance.

## Who uses it

A Service Mode installation has two planes:

- A **platform superadmin** creates, suspends, exports, and terminates customer tenants.
- A **customer administrator** signs in normally and manages only the users, devices, groups, configurations,
  enrollment, and approved applications that already belong to that customer.

The superadmin console does not include tenant impersonation. Support should rely on consented diagnostics or a
customer export, not silently becoming a customer user.

## Tenant lifecycle

1. Open **Customers** as a superadmin and choose **Create customer**.
2. Supply the customer name, initial administrator name/email, and the operator's current password.
3. Save the one-time initial credential shown by the server. It is not retained by the console.
4. The tenant begins with an empty device group and a named initial configuration. It has no invented device records;
   enrolling a device is a deliberate customer-admin action.

Suspending a tenant prevents that tenant's users from signing in or continuing a console session. It does not remotely
wipe enrolled devices and does not block device-authenticated check-ins; they retain their last applied configuration.

## Export and termination

**Export** currently produces a versioned metadata record only. It intentionally excludes credentials, password
hashes, enrollment secrets, and the server-side tenant file path. It is not yet a full data portability archive.

**Terminate** is irreversible and requires the operator's current password. It is deliberately distinct from routine
device browsing: if enrolled devices exist, a normal deletion is refused; termination is the explicit account-closure
operation that removes the tenant records. Historical backups are retained according to the operator's backup policy,
not erased instantly by this action.

## Security constraints

- Enable Service Mode only with `usage.scenario=shared` on a clean/shared deployment path.
- Keep the platform-superadmin credential separate from all customer credentials.
- Treat exports as customer data even though they exclude secrets.
- Moving a device between customers requires factory reset and re-enrollment; do not build a cross-customer move
  shortcut.
