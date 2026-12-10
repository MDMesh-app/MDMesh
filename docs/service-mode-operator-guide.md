# Service Mode Operator Guide (Draft)

**Status:** Draft. See [Upgrade and recovery](UPGRADING.md#recovery-and-rollback) for deployment guidance.

## Install and promote

Choose Private or Shared when creating the installation's database. Moving an existing Private deployment to
Shared requires a fresh Shared installation and device re-enrollment. An in-place update keeps the existing scenario.

For a fresh Shared installation from a source checkout, use the command for your installation method.

```sh
sudo env USAGE_SCENARIO=shared MDMESH_SHARED_PROFILE=trusted-family ./setup.sh --native
MDMESH_USAGE_SCENARIO=shared MDMESH_SHARED_PROFILE=trusted-family ./setup.sh
```

Use `service-provider` instead of `trusted-family` to start directly in Service Provider. Sign in as `superadmin`
with the temporary credentials printed during setup and choose a new password.

In Trusted Family, **Settings → Operating profile** offers a one-way promotion to Service Provider. It requires
explicit confirmation and the superadmin's current password, ends all console sessions, and keeps existing customer
enrollments. Preserve the application data directory when restoring the database so the Service Provider seal survives.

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
4. The tenant begins with an empty default enrollment group and a named initial configuration. Enrolled devices join
   that group automatically. The Enroll page preselects the tenant's initial configuration when the signed-in user
   can access it. The user can select another configuration before creating the code.

Suspending a tenant prevents that tenant's users from signing in or continuing a console session. It does not remotely
wipe enrolled devices and does not block device-authenticated check-ins; they retain their last applied configuration.

## Device groups

- Customer administrators can create, rename, or delete empty groups under **Settings → Device groups**. The default
  enrollment group can be renamed and is protected from deletion.
- On **Devices**, select one or more devices and choose **Change device groups**. To move a device, add it to the
  destination group before removing it from the original group. Removing the last group automatically puts the
  device back in the default enrollment group.
- Grant access to groups under **Settings → Users & roles**. A device can belong to multiple groups, and a user with
  access to any of those groups can see the device. Configuration grants are managed separately.

## Trusted Family administration

When signed in as superadmin, select an active customer when creating a configuration or generating an enrollment
code. A duplicate stays with the source configuration's customer. Each enrolled device belongs to the customer
that owns its configuration and joins that customer's default device group. Use your own family customer for personal
devices. Built-in platform templates are separate from customer configurations.

In **Settings → Agent rollout**, select an active customer before starting or reviewing a rollout. Canary selection,
progress, promotion, and cancellation all apply to that customer's fleet. Repeat for each customer you intend to update.

Before promoting to Service Provider, resolve any devices owned by the platform from an older installation. Remove
those records or reset and re-enroll the devices under a customer. Promotion stops old platform enrollment codes.
Customer-owned devices, configurations, and enrollment codes keep their existing ownership.

## Service Provider administration

The superadmin console contains **Overview**, **Customers**, and **Settings**. It shows platform health, update
status, and aggregate customer usage. Platform account management is for superadmin accounts. Customers sign in
separately to manage their devices, configurations, enrollment, and app libraries. Their older platform-owned
configuration records can remain in the database while the platform console excludes them.

Customer admins handle agent canaries and rollouts for their own fleet in **Settings → Agent rollout**.
The platform superadmin remains responsible for server upgrades and the verified agent available from the server.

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
