# Console users and roles

<sub>[← README](../README.md) · [Deploy](../DEPLOY.md) · [Upgrading](UPGRADING.md) · [Operations](OPERATIONS.md) · **Users and roles** · [Devices](DEVICES.md) · [Configurations](CONFIGURATIONS.md) · [Kiosk mode](KIOSK.md) · [Structure](../STRUCTURE.md) · [Contributing](../CONTRIBUTING.md) · [Releasing](../RELEASING.md)</sub>

Open **Settings → Users & roles** (`/settings#users`). The section needs the server and console from the same
release; it uses the existing database tables and needs no schema migration or agent update.

## Who can manage accounts

Super-admins and organization admins can create, edit and delete accounts within the server's existing organization
boundaries.

The section and its Settings navigation link appear only for account administrators: a role with the `settings`
permission alone does not grant account administration. The server reports administration capabilities through
`GET /rest/private/users/management`; the console does not assume an admin role ID.

## Accounts

### Create or edit an account

Create an account with a unique login, a password, a role and optionally a name and email. The console asks for a
password of at least 8 characters, as Change password does.

When editing, leave both password fields empty to keep the existing password. An edit without a password preserves
any pending password reset. Setting another account's password ends its existing sessions and applies the server's
password reset policy.

Creating an account, deleting one, and changing another account's email or password ask for your own current
password, on the server too.

> [!NOTE]
> API clients send its MD5 (hex) as `oldPassword` in the body of `PUT /rest/private/users` or
> `DELETE /rest/private/users/other/{id}`.

### Limit what an account reaches

Access can cover all devices/configurations, or selected device groups/configurations. A restricted list with nothing
selected grants access to none, and a new account starts that way.

The editor loads the account's complete access lists before allowing a save. An unavailable access-options request
blocks saving, so it cannot silently replace restrictions.

Nobody but a super-admin can give access they don't have themselves: the "All" options are unavailable if you are
limited to a selection. An account that reaches more than you do is marked "Beyond your access" and can't be opened,
edited, deleted or signed in as.

### Accounts you can't change here

- Your own account cannot be edited or deleted here; change your password in **Settings**.
- Only a super-admin can edit or delete a super-admin account. The console shows no Delete button for super-admin
  accounts, but the server accepts the deletion from another super-admin.

The console submits explicit account fields only, never account secrets or role permission objects.

## Roles

### Who can manage roles

| Installation | Who manages roles |
|---|---|
| Single-customer | An organization admin or super-admin can create roles and choose their permissions. |
| Multi-customer | Global role management is reserved for super-admins. Organization admins can still assign the available roles to accounts in their organization. |

### What the role editor allows

The role editor lists only editable roles. The built-in organization-admin and super-admin roles are protected on the
server, including against direct API calls.

Only permission IDs from the server's assignable permission list are accepted, and an organization admin can add only
permissions their own role holds.

A role assigned to any account cannot be deleted: reassign the accounts first. Role and permission changes are
transactional and recorded in the audit log. Role descriptions survive list/edit/save round trips.

### When changes take effect

Permission checks run on every server request. An open console refreshes its role when the tab becomes visible again
or the page is reloaded, as in v0.4.0.

## Related

Failed sign-ins are limited per browser, per address and per account ([sign-in limits](OPERATIONS.md#sign-in-limits)). The audit
log records sign-ins, changes and the commands sent to devices, with who did it and from where
([audit events](OPERATIONS.md#audit-events)).
