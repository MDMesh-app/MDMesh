# ADR 0010: Service-mode operator contract

**Status:** Accepted for the first Service Mode implementation

## Context

MDMesh inherited a `Customer` data boundary from Headwind. Shared installations
already seed a master customer and a `superadmin`, and most operational data is
customer-scoped. The inherited customer resource is not a suitable service
interface: it exposes CRM-style fields and a superadmin impersonation route,
has no console page, and does not define a service tenant lifecycle.

Service Mode is an opt-in shared installation: a Customer represents one
independent family or organization. It is not the same as a limited user inside
a normal private installation.

## Decision

### Scope and authority

- Service-mode operator endpoints exist only when `usage.scenario=shared`.
- They are superadmin-only. Customer users never supply a `customerId` to gain
  access to another tenant; normal resource authorization continues to derive
  their customer from the signed-in user.
- The supported endpoints live under `/rest/private/service/customers`. They
  do not expand or bless the legacy `/rest/private/customers` API.
- The Service Mode console is visible only to a superadmin and contains no
  impersonation control.

### Lifecycle

The initial supported tenant states are intentionally small:

- `active`: customer users can sign in and manage their tenant.
- `suspended`: customer console sessions and new sign-ins are refused. Existing
  enrolled devices retain their last configuration and can continue their
  device-authenticated check-ins; no command delivery is newly enabled by the
  suspension state.

Deletion is an explicit destructive operation, not a state. A normal deletion
refuses while devices remain. A separate, explicit platform termination
confirmation may revoke/remove that tenant's device records as part of account
closure; it is not ordinary cross-tenant device management. A customer's data
cannot be claimed to disappear from historical database backups immediately.

### First operator API and console

The first vertical slice provides a tenant-safe list/detail view plus create,
suspend, and resume operations. Create produces an initial customer
administrator with a one-time credential response. Every lifecycle mutation
requires the operator's current password and emits an audit event. The console
shows the credential once and never offers customer impersonation.

Customer creation may use the existing Customer DAO bootstrap mechanics, but a
new request/response contract owns the public fields. Legacy CRM status fields
are neither sent to nor interpreted by the Service Mode console.

### Deferred work

- Customer export and deletion.
- Per-tenant quotas, invitation email, private APK catalogues, billing, public
  sign-up, and role templates.
- Moving a device between customers. That remains factory reset and
  re-enrollment.

## Consequences

- A shared installation gains a supported, reviewable operator workflow before
  it is recommended for others to run.
- Suspending a tenant does not remotely wipe or break a child's/customer's
  device; it freezes the management plane while preserving its last known safe
  state.
- Existing private installations retain their current behavior. They do not
  acquire a customer-management console or a conversion path.
- A later deletion implementation must be conservative around enrolled devices
  and backups rather than reusing the inherited delete endpoint as-is.

## Verification requirements

- Java tests prove private-mode rejection, non-superadmin rejection, and
  suspended customer sign-in/session rejection.
- Web tests prove the operator navigation/page is superadmin-only and never
  presents impersonation.
- A two-customer live test on the disposable shared-mode `.25` host proves a
  customer admin sees only its own devices/configurations/enrollment options.
