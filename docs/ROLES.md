# Roles

<sub>[← README](../README.md) · [Accounts](USER_MANAGEMENT.md) · **Roles**</sub>

A role is a set of permissions. Every [account](USER_MANAGEMENT.md) has one. Roles are on the same page as accounts:
**Settings → Users & roles** (`/settings#users`).

## Who can manage roles

| Installation | Who manages roles |
|---|---|
| Single-customer | An organization admin or super-admin can create roles and choose their permissions. |
| Multi-customer | Global role management is reserved for super-admins. Organization admins can still assign the available roles to accounts in their organization. |

## What the role editor allows

The role editor lists only editable roles. The built-in organization-admin and super-admin roles are protected on the
server, including against direct API calls.

Only permission IDs from the server's assignable permission list are accepted, and an organization admin can add only
permissions their own role holds.

A role assigned to any account cannot be deleted: reassign the accounts first. Role and permission changes are
transactional and recorded in the audit log. Role descriptions survive list/edit/save round trips.

Permission checks run on every server request. An open console refreshes its role when the tab becomes visible again
or the page is reloaded, as in v0.4.0.

**Next:** [Updating](UPGRADING.md)
