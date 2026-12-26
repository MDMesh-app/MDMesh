# Accounts

<sub>[← README](../README.md) · **Accounts** · [Roles](ROLES.md)</sub>

<a id="console-users-and-roles"></a>Each person who uses the console has an account, with a [role](ROLES.md) that says what they can do. Open
**Settings → Users & roles** (`/settings#users`).

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="readme/page-users-dark.webp">
  <img src="readme/page-users-light.webp" alt="Users and roles: the accounts, each with its role and what it can reach, and a New user button">
</picture>

<a id="accounts"></a>

## Create or edit an account

Create an account with a unique login, a password, a role and optionally a name and email. The console asks for a
password of at least 8 characters, as Change password does.

When editing, leave both password fields empty to keep the existing password. An edit without a password preserves
any pending password reset. Setting another account's password ends its existing sessions and applies the server's
password reset policy.

Creating an account, deleting one, and changing another account's email or password ask for your own current
password, on the server too.

API clients send its MD5 (hex) as `oldPassword` in the body of `PUT /rest/private/users` or
`DELETE /rest/private/users/other/{id}`.

## Limit what an account reaches

Access can cover all devices/configurations, or selected device groups/configurations. A restricted list with nothing
selected grants access to none, and a new account starts that way.

The editor loads the account's complete access lists before allowing a save. An unavailable access-options request
blocks saving, so it cannot silently replace restrictions.

Nobody but a super-admin can give access they don't have themselves: the "All" options are unavailable if you are
limited to a selection. An account that reaches more than you do is marked "Beyond your access" and can't be opened,
edited, deleted or signed in as.

## Accounts you can't change here

- Your own account cannot be edited or deleted here; change your password in **Settings**.
- Only a super-admin can edit or delete a super-admin account. The console shows no Delete button for super-admin
  accounts, but the server accepts the deletion from another super-admin.

The console submits explicit account fields only, never account secrets or role permission objects.

## Who can manage accounts

Super-admins and organization admins can create, edit and delete accounts within the server's existing organization
boundaries.

The section and its Settings navigation link appear only for account administrators: a role with the `settings`
permission alone does not grant account administration. The server reports administration capabilities through
`GET /rest/private/users/management`; the console does not assume an admin role ID.

The section needs the server and console from the same release; it uses the existing database tables and needs no schema
migration or agent update.

## Related

[Sign-in limits](SERVER_SECURITY.md#sign-in-limits) per browser, address and account, and the [audit
log](OPERATIONS.md#server-logs) of who did what, and from where.

**Next:** [Roles](ROLES.md)

## On other pages

These sections moved. Old links to them land here.

<a id="roles"></a>[Roles](ROLES.md) ·
<a id="who-can-manage-roles"></a>[Who can manage roles](ROLES.md#who-can-manage-roles) ·
<a id="what-the-role-editor-allows"></a>[What the role editor allows](ROLES.md#what-the-role-editor-allows)
