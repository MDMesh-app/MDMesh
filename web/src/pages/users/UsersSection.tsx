import { useEffect, useRef, useState, type ReactNode } from 'react';
import { defineMessages, useIntl, type IntlShape, type NoMessageValues } from 'react-intl';
import { useAuth } from '../../auth/AuthContext';
import { getSwr, setSwr } from '../../data/swrCache';
import {
  deleteRole,
  deleteUser,
  listAssignableRoles,
  listEditableRoles,
  listPermissions,
  listUsers,
  managementError,
  type ManagedUser,
  type Permission,
  type UserRole,
  type ManagementCapabilities,
} from '../../api/users';
import {
  Badge,
  Button,
  Callout,
  Card,
  Collapse,
  EmptyState,
  ErrorState,
  Field,
  IconPencil,
  IconPlus,
  IconTrash,
  Menu,
  Modal,
  PasswordInput,
  SearchInput,
  SkeletonRows,
  Table,
  TabPanel,
  Tabs,
  Toggletip,
  isRowClick,
  noShiftSelect,
  useStickyValue,
  useTableFits,
  useToast,
  type MenuItem,
} from '../../ui';
import { loneButtonItem } from '../../ui/loneAction';
import { useRefocusAfterRemove } from '../../ui/useRefocusAfterRemove';
import { UserEditor } from './UserEditor';
import { RoleEditor } from './RoleEditor';
import { usersMessages as m } from './messages';
import './UsersSection.css';

type Snapshot = {
  capabilities: ManagementCapabilities;
  users: ManagedUser[];
  assignable: UserRole[];
  roles: UserRole[];
  permissions: Permission[];
};
type Deleting = { kind: 'user' | 'role'; id: number; name: string };
type View = 'users' | 'roles';

const TABS_ID = 'v2-users-tabs';

const sectionMessages = defineMessages<
  Record<
    | 'allDevices'
    | 'selectedGroups'
    | 'allConfigs'
    | 'selectedConfigs'
    | 'newRole'
    | 'newUser'
    | 'userDeleted'
    | 'roleDeleted'
    | 'edit'
    | 'delete'
    | 'noMatchingUsers'
    | 'noUsersYet'
    | 'badgeYou'
    | 'beyondAccessTitle'
    | 'beyondAccess'
    | 'colUser'
    | 'colEmail'
    | 'colRole'
    | 'colAccess'
    | 'colActions'
    | 'rolesLabel'
    | 'noMatchingRoles'
    | 'noEditableRoles'
    | 'colDescription'
    | 'colPermissions'
    | 'manageLabel'
    | 'tabUsers'
    | 'tabRoles'
    | 'searchRoles'
    | 'searchUsers'
    | 'adminRolesProtected'
    | 'userSaved'
    | 'userSavedBody'
    | 'roleSaved'
    | 'roleSavedBody'
    | 'cancel'
    | 'deleting'
    | 'deleteRole'
    | 'deleteUser'
    | 'deleteRoleNote'
    | 'deleteUserNote'
    | 'currentPassword'
    | 'currentPasswordHelp'
    | 'showCurrentPassword',
    NoMessageValues
  > & {
    rowActionAria: { action: string; name: string };
    moreActions: { name: string };
    userDeletedBody: { name: string };
    roleDeletedBody: { name: string };
    deleteTitle: { name: string };
  }
>({
  allDevices: { id: 'users.section.access.allDevices', defaultMessage: 'All devices' },
  selectedGroups: { id: 'users.section.access.selectedGroups', defaultMessage: 'Selected device groups' },
  allConfigs: { id: 'users.section.access.allConfigs', defaultMessage: 'All configurations' },
  selectedConfigs: { id: 'users.section.access.selectedConfigs', defaultMessage: 'Selected configurations' },
  rowActionAria: { id: 'users.section.rowActionAria', defaultMessage: '{action} {name}' },
  moreActions: { id: 'users.section.moreActions', defaultMessage: 'More actions for {name}' },
  newRole: { id: 'users.section.newRole', defaultMessage: 'New role' },
  newUser: { id: 'users.section.newUser', defaultMessage: 'New user' },
  userDeleted: { id: 'users.section.toast.userDeleted', defaultMessage: 'User deleted' },
  userDeletedBody: { id: 'users.section.toast.userDeletedBody', defaultMessage: '{name} can no longer sign in.' },
  roleDeleted: { id: 'users.section.toast.roleDeleted', defaultMessage: 'Role deleted' },
  roleDeletedBody: { id: 'users.section.toast.roleDeletedBody', defaultMessage: '{name} is no longer available.' },
  edit: { id: 'users.section.action.edit', defaultMessage: 'Edit' },
  delete: { id: 'users.section.action.delete', defaultMessage: 'Delete' },
  noMatchingUsers: { id: 'users.section.empty.matchingUsers', defaultMessage: 'No matching users' },
  noUsersYet: { id: 'users.section.empty.noUsers', defaultMessage: 'No users yet' },
  badgeYou: { id: 'users.section.badge.you', defaultMessage: 'You' },
  beyondAccessTitle: {
    id: 'users.section.badge.beyondAccessTitle',
    defaultMessage: 'This account reaches more than you do, or only a super-admin manages it.',
  },
  beyondAccess: { id: 'users.section.badge.beyondAccess', defaultMessage: 'Beyond your access' },
  colUser: { id: 'users.section.col.user', defaultMessage: 'User' },
  colEmail: { id: 'users.section.col.email', defaultMessage: 'Email' },
  colRole: { id: 'users.section.col.role', defaultMessage: 'Role' },
  colAccess: { id: 'users.section.col.access', defaultMessage: 'Access' },
  colActions: { id: 'users.section.col.actions', defaultMessage: 'Actions' },
  rolesLabel: { id: 'users.section.roles.label', defaultMessage: 'Roles' },
  noMatchingRoles: { id: 'users.section.empty.matchingRoles', defaultMessage: 'No matching roles' },
  noEditableRoles: { id: 'users.section.empty.noRoles', defaultMessage: 'No editable roles yet' },
  colDescription: { id: 'users.section.col.description', defaultMessage: 'Description' },
  colPermissions: { id: 'users.section.col.permissions', defaultMessage: 'Permissions' },
  manageLabel: { id: 'users.section.tabs.label', defaultMessage: 'Manage' },
  tabUsers: { id: 'users.section.tabs.users', defaultMessage: 'Users' },
  tabRoles: { id: 'users.section.tabs.roles', defaultMessage: 'Roles' },
  searchRoles: { id: 'users.section.search.roles', defaultMessage: 'Search roles' },
  searchUsers: { id: 'users.section.search.users', defaultMessage: 'Search users' },
  adminRolesProtected: {
    id: 'users.section.roles.protectedNote',
    defaultMessage: 'Administrator roles are protected, so only roles you can edit are listed.',
  },
  userSaved: { id: 'users.section.toast.userSaved', defaultMessage: 'User saved' },
  userSavedBody: { id: 'users.section.toast.userSavedBody', defaultMessage: 'The account list is up to date.' },
  roleSaved: { id: 'users.section.toast.roleSaved', defaultMessage: 'Role saved' },
  roleSavedBody: { id: 'users.section.toast.roleSavedBody', defaultMessage: 'The role list is up to date.' },
  deleteTitle: {
    id: 'users.section.delete.title',
    defaultMessage: 'Delete {name}?',
    description: 'DESTRUCTIVE: confirmation dialog title when deleting a user or role',
  },
  cancel: { id: 'users.section.delete.cancel', defaultMessage: 'Cancel' },
  deleting: { id: 'users.section.delete.pending', defaultMessage: 'Deleting' },
  deleteRole: {
    id: 'users.section.delete.role',
    defaultMessage: 'Delete role',
    description: 'DESTRUCTIVE: confirm button to delete a role',
  },
  deleteUser: {
    id: 'users.section.delete.user',
    defaultMessage: 'Delete user',
    description: 'DESTRUCTIVE: confirm button to delete a user account',
  },
  deleteRoleNote: {
    id: 'users.section.delete.roleNote',
    defaultMessage: 'Only a role no one is assigned to can be deleted.',
  },
  deleteUserNote: {
    id: 'users.section.delete.userNote',
    defaultMessage: 'This account can no longer sign in to the console.',
  },
  currentPassword: { id: 'users.section.delete.currentPassword', defaultMessage: 'Your current password' },
  currentPasswordHelp: {
    id: 'users.section.delete.currentPasswordHelp',
    defaultMessage: 'Needed to delete an account.',
  },
  showCurrentPassword: {
    id: 'users.section.delete.showCurrentPassword',
    defaultMessage: 'Show your current password',
  },
});

/** What the account reaches, as one line. */
const accessText = (intl: IntlShape, u: ManagedUser) =>
  `${intl.formatMessage(u.allDevicesAvailable ? sectionMessages.allDevices : sectionMessages.selectedGroups)} · ${intl.formatMessage(
    u.allConfigAvailable ? sectionMessages.allConfigs : sectionMessages.selectedConfigs,
  )}`;

/** Parts of a stacked row's line, joined by " · " (an empty part is left out). */
const joined = (...parts: Array<string | undefined>) => parts.filter(Boolean).join('\u00a0· ');

/**
 * A cell's text, wrapped in full when its column is narrow. One long word (an email, a login, a host) breaks after its
 * @ and before a dot first; text with spaces wraps at them, so a sentence's dot never starts a line.
 */
function CellText({ text, sub }: { text: string; sub?: boolean }) {
  const parts = /\s/.test(text)
    ? [text]
    : text.split(/(?<=@)|(?=\.)/).flatMap((part, i) => (i ? [<wbr key={i} />, part] : [part]));
  return <span className={sub ? 'v2-users-cell v2-users-cell--sub' : 'v2-users-cell'}>{parts}</span>;
}

/** Row actions, shown at rest on every row: a "…" menu, or its one safe action as a visible button (loneButtonItem). */
function RowActions({ name, items }: { name: string; items: MenuItem[] }) {
  const intl = useIntl();
  if (items.length === 0) return null;
  const only = loneButtonItem(items);
  return (
    <div className="v2-rowactions">
      {only ? (
        <Button
          size="sm"
          variant="ghost"
          aria-label={intl.formatMessage(sectionMessages.rowActionAria, { action: only.textValue ?? '', name })}
          onClick={only.onSelect}
        >
          {only.label}
        </Button>
      ) : (
        <Menu label={intl.formatMessage(sectionMessages.moreActions, { name })} iconSize="xs" items={items} />
      )}
    </div>
  );
}

/**
 * The page's primary, New user or New role by the open tab. Without `onClick` it is drawn disabled, so the header has
 * it from the first frame and nothing moves when the page can use it.
 */
export function NewButton({ roles = false, onClick }: { roles?: boolean; onClick?: () => void }) {
  const intl = useIntl();
  return (
    <Button variant="primary" size="lg" icon={<IconPlus />} disabled={!onClick} onClick={onClick}>
      {intl.formatMessage(roles ? sectionMessages.newRole : sectionMessages.newUser)}
    </Button>
  );
}

/**
 * The Users & roles page's card (pages/UsersPage): the page's header names it, so the card starts at its toolbar.
 * `header` draws that header with the page's primary, New user or New role by the open tab, as other pages do.
 */
export function UsersSection({
  capabilities,
  header,
}: {
  capabilities: ManagementCapabilities;
  header: (actions?: ReactNode) => ReactNode;
}) {
  const intl = useIntl();
  const { user } = useAuth();
  const toast = useToast();
  const usersCacheKey = `users:snapshot:${user?.id ?? user?.login ?? ''}`;
  const warm = getSwr<Snapshot>(usersCacheKey);
  const [data, setData] = useState<Snapshot | null>(() => warm ?? null);
  const [revision, setRevision] = useState(0);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(() => !warm);
  const [tab, setTab] = useState<View>('users');
  const [q, setQ] = useState('');
  const [editingUser, setEditingUser] = useState<ManagedUser | 'new' | null>(null);
  const [editingRole, setEditingRole] = useState<UserRole | 'new' | null>(null);
  // Each opening is a fresh form (a new key); a closed dialog stays mounted with what it showed, so it animates out.
  const [session, setSession] = useState(0);
  const shownUser = useStickyValue(editingUser);
  const shownRole = useStickyValue(editingRole);
  const [deleting, setDeleting] = useState<Deleting | null>(null);
  // After a delete, focus goes to the next row rather than falling to the page with the deleted row's "…".
  const deleteFocus = useRefocusAfterRemove();
  const shownDelete = useStickyValue(deleting);
  const [deleteError, setDeleteError] = useState('');
  // Deleting an account takes the caller's own current password; kept for this dialog only
  const [deletePassword, setDeletePassword] = useState('');
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    const controller = new AbortController();
    // A reload after a save or delete keeps the table up until the new one is in (rows keep their place and focus).
    if (!warm) setLoading(true);
    setError('');
    (async () => {
      if (!capabilities.users) return { capabilities, users: [], assignable: [], roles: [], permissions: [] };
      const [users, assignable, roles, permissions] = await Promise.all([
        listUsers(controller.signal),
        listAssignableRoles(controller.signal),
        capabilities.roles ? listEditableRoles(controller.signal) : Promise.resolve([]),
        capabilities.roles ? listPermissions(controller.signal) : Promise.resolve([]),
      ]);
      const snap: Snapshot = {
        capabilities,
        users: users ?? [],
        assignable: assignable ?? [],
        roles: roles ?? [],
        permissions: permissions ?? [],
      };
      setSwr(usersCacheKey, snap);
      return snap;
    })()
      .then((snapshot) => {
        if (!controller.signal.aborted) setData(snapshot);
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(managementError(e));
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => controller.abort();
  }, [revision, user, capabilities]);
  // The shell remounts pages across account changes. A permission refresh also closes open administration forms and
  // drops the lists loaded for the old permissions until the new ones are in.
  const prevUser = useRef(user);
  useEffect(() => {
    if (prevUser.current === user) return;
    prevUser.current = user;
    setEditingUser(null);
    setEditingRole(null);
    setDeleting(null);
    setDeletePassword('');
    setData(null);
    setLoading(true);
  }, [user]);
  const editUser = (target: ManagedUser | 'new') => {
    setSession((n) => n + 1);
    setEditingUser(target);
  };
  const editRole = (target: UserRole | 'new') => {
    setSession((n) => n + 1);
    setEditingRole(target);
  };
  const saved = (title: string, body: string) => {
    setEditingUser(null);
    setEditingRole(null);
    setDeleting(null);
    setDeletePassword('');
    toast.push('ok', title, body);
    setRevision((r) => r + 1);
  };
  const confirmDelete = async () => {
    if (!deleting || busy || (deleting.kind === 'user' && !deletePassword)) return;
    setBusy(true);
    setDeleteError('');
    try {
      if (deleting.kind === 'user') await deleteUser(deleting.id, deletePassword);
      else await deleteRole(deleting.id);
      // Gone from the list now, not when the reload lands: a failed reload can't leave it listed, nor a second
      // Delete reach it.
      const { kind, id } = deleting;
      setData((d) => {
        if (!d) return d;
        if (kind === 'user') return { ...d, users: d.users.filter((u) => u.id !== id) };
        return { ...d, roles: d.roles.filter((r) => r.id !== id), assignable: d.assignable.filter((r) => r.id !== id) };
      });
      if (deleting.kind === 'user') {
        saved(
          intl.formatMessage(sectionMessages.userDeleted),
          intl.formatMessage(sectionMessages.userDeletedBody, { name: deleting.name }),
        );
      } else {
        saved(
          intl.formatMessage(sectionMessages.roleDeleted),
          intl.formatMessage(sectionMessages.roleDeletedBody, { name: deleting.name }),
        );
      }
    } catch (e) {
      setDeleteError(managementError(e));
    } finally {
      setBusy(false);
    }
  };
  const askDelete = (kind: 'user' | 'role', id: number, name: string) => {
    deleteFocus.remember();
    setDeleteError('');
    setDeletePassword('');
    setDeleting({ kind, id, name });
  };
  const cancelDelete = () => {
    deleteFocus.forget();
    setDeleting(null);
    setDeletePassword('');
  };
  const [usersBox, tableFits] = useTableFits();
  if (!capabilities.users) return null;
  const needle = q.trim().toLowerCase();
  const rolesTab = tab === 'roles' && !!data?.capabilities.roles;
  const iAmSuper = !!(user?.superAdmin || user?.userRole?.superAdmin);
  // The server decides (UserResource.getUsers, UserDAO.manageableAccounts); the caller's own row has its own routes.
  const beyondReach = (u: ManagedUser) => u.id !== user?.id && u.editable === false;

  const editLabel = intl.formatMessage(sectionMessages.edit);
  const deleteLabel = intl.formatMessage(sectionMessages.delete);

  /** What this account may do to another one (the server enforces the same). */
  const userActions = (u: ManagedUser): MenuItem[] => {
    if (u.id === user?.id || u.editable === false || (u.userRole?.superAdmin && !iAmSuper)) return [];
    const items: MenuItem[] = [
      { key: 'edit', label: editLabel, textValue: editLabel, icon: <IconPencil size={15} />, onSelect: () => editUser(u) },
    ];
    if (!u.userRole?.superAdmin) {
      items.push({
        key: 'delete',
        label: deleteLabel,
        textValue: deleteLabel,
        icon: <IconTrash size={15} />,
        danger: true,
        onSelect: () => askDelete('user', u.id!, u.login),
      });
    }
    return items;
  };
  const roleActions = (r: UserRole): MenuItem[] => [
    { key: 'edit', label: editLabel, textValue: editLabel, icon: <IconPencil size={15} />, onSelect: () => editRole(r) },
    {
      key: 'delete',
      label: deleteLabel,
      textValue: deleteLabel,
      icon: <IconTrash size={15} />,
      danger: true,
      onSelect: () => askDelete('role', r.id!, r.name),
    },
  ];

  const shownUsers = data
    ? data.users.filter((u) => `${u.login} ${u.name ?? ''} ${u.email ?? ''}`.toLowerCase().includes(needle))
    : [];
  const noUsers = (
    <EmptyState bare title={intl.formatMessage(needle ? sectionMessages.noMatchingUsers : sectionMessages.noUsersYet)} />
  );
  const openUser = (u: ManagedUser) => {
    if (userActions(u).length) editUser(u);
  };
  const badges = (u: ManagedUser) => (
    <>
      {u.id === user?.id ? <Badge tone="neutral">{intl.formatMessage(sectionMessages.badgeYou)}</Badge> : null}
      {beyondReach(u) ? (
        <Toggletip hover content={intl.formatMessage(sectionMessages.beyondAccessTitle)}>
          <Badge tone="neutral">{intl.formatMessage(sectionMessages.beyondAccess)}</Badge>
        </Toggletip>
      ) : null}
    </>
  );

  const usersLabel = intl.formatMessage(m.users);
  // Where the table doesn't fit (a phone, or a narrow window with the sidebar): a row each, its text wrapped in full:
  // the name, then the login and email, then the role and access.
  const usersRows =
    shownUsers.length === 0 ? (
      noUsers
    ) : (
      <ul className="v2-users-rows" aria-label={usersLabel}>
        {shownUsers.map((u) => (
          <li
            key={u.id}
            className="v2-users-row"
            onMouseDown={noShiftSelect}
            onClick={(e) => {
              if (isRowClick(e)) openUser(u);
            }}
          >
            <span className="v2-users-row__text">
              <span className="v2-users-row__name">
                <span>{u.name || u.login}</span>
                {badges(u)}
              </span>
              {u.name || u.email ? (
                <span className="v2-users-row__meta">{joined(u.name ? u.login : undefined, u.email)}</span>
              ) : null}
              <span className="v2-users-row__meta">{joined(u.userRole?.name, accessText(intl, u))}</span>
            </span>
            <RowActions name={u.login} items={userActions(u)} />
          </li>
        ))}
      </ul>
    );

  const usersTable = data ? (
    <Table
      minWidth={600}
      aria-label={usersLabel}
      className="v2-users-table"
      empty={noUsers}
      rowKey={(u) => u.id!}
      rows={shownUsers}
      onRowClick={openUser}
      columns={[
        {
          key: 'user',
          header: intl.formatMessage(sectionMessages.colUser),
          className: 'v2-users-col v2-users-col--wide',
          cell: (u) => (
            <span className="v2-users-who">
              <span className="v2-users-who__line">
                <CellText text={u.name || u.login} />
                {badges(u)}
              </span>
              {u.name ? <CellText text={u.login} sub /> : null}
            </span>
          ),
        },
        {
          key: 'email',
          header: intl.formatMessage(sectionMessages.colEmail),
          className: 'v2-users-col',
          cell: (u) => (u.email ? <CellText text={u.email} /> : '—'),
        },
        {
          key: 'role',
          header: intl.formatMessage(sectionMessages.colRole),
          className: 'v2-users-col',
          cell: (u) => <CellText text={u.userRole?.name || '—'} />,
        },
        {
          key: 'access',
          header: intl.formatMessage(sectionMessages.colAccess),
          className: 'v2-users-col v2-users-col--wide',
          cell: (u) => <CellText text={accessText(intl, u)} />,
        },
        {
          key: 'actions',
          header: intl.formatMessage(sectionMessages.colActions),
          headerHidden: true,
          shrink: true,
          align: 'right',
          cell: (u) => <RowActions name={u.login} items={userActions(u)} />,
        },
      ]}
    />
  ) : null;
  const usersView = data ? <div ref={usersBox}>{tableFits ? usersTable : usersRows}</div> : null;

  const rolesTable = data ? (
    <Table
      minWidth={480}
      aria-label={intl.formatMessage(sectionMessages.rolesLabel)}
      className="v2-users-table"
      empty={
        <EmptyState
          bare
          title={intl.formatMessage(needle ? sectionMessages.noMatchingRoles : sectionMessages.noEditableRoles)}
        />
      }
      rowKey={(r) => r.id!}
      rows={data.roles.filter((r) => `${r.name} ${r.description ?? ''}`.toLowerCase().includes(needle))}
      onRowClick={(r) => editRole(r)}
      columns={[
        {
          key: 'name',
          header: intl.formatMessage(sectionMessages.colRole),
          className: 'v2-users-col',
          cell: (r) => <CellText text={r.name} />,
        },
        {
          key: 'description',
          header: intl.formatMessage(sectionMessages.colDescription),
          className: 'v2-users-col v2-users-col--wide',
          cell: (r) => (r.description ? <CellText text={r.description} /> : '—'),
        },
        {
          key: 'permissions',
          header: intl.formatMessage(sectionMessages.colPermissions),
          align: 'right',
          shrink: true,
          cell: (r) => <span className="v2-num">{(r.permissions ?? []).length}</span>,
        },
        {
          key: 'actions',
          header: intl.formatMessage(sectionMessages.colActions),
          headerHidden: true,
          shrink: true,
          align: 'right',
          cell: (r) => <RowActions name={r.name} items={roleActions(r)} />,
        },
      ]}
    />
  ) : null;

  const searchLabel = intl.formatMessage(rolesTab ? sectionMessages.searchRoles : sectionMessages.searchUsers);

  return (
    <>
      {/* The page's primary waits for the accounts and roles its dialog offers; with none to load it has no use. */}
      {header(
        error && !data ? null : (
          <NewButton
            roles={rolesTab}
            onClick={data ? () => (rolesTab ? editRole('new') : editUser('new')) : undefined}
          />
        ),
      )}
      <Card padding="list" className="v2-users">
        {error ? (
          <div className="v2-users-pad">
            <ErrorState thing={intl.formatMessage(m.failed)} detail={error} onRetry={() => setRevision((r) => r + 1)} />
          </div>
        ) : null}
        {loading && !data ? (
          <SkeletonRows count={3} label={intl.formatMessage(m.loading)} />
        ) : data ? (
          <>
            <div className="v2-users-toolbar">
              {data.capabilities.roles ? (
                <Tabs<View>
                  aria-label={intl.formatMessage(sectionMessages.manageLabel)}
                  size="md"
                  idBase={TABS_ID}
                  value={tab}
                  onChange={(next) => {
                    if (next === tab) return;
                    setTab(next);
                    setQ('');
                  }}
                  items={[
                    { key: 'users', label: intl.formatMessage(sectionMessages.tabUsers) },
                    { key: 'roles', label: intl.formatMessage(sectionMessages.tabRoles) },
                  ]}
                />
              ) : null}
              <SearchInput
                className="v2-users-search"
                value={q}
                onChange={setQ}
                placeholder={searchLabel}
                aria-label={searchLabel}
              />
            </div>
            {data.capabilities.roles ? (
              <TabPanel idBase={TABS_ID} tabKey={tab} className="v2-users-panel">
                {rolesTab ? (
                  <>
                    <div className="v2-users-pad">
                      <Callout>{intl.formatMessage(sectionMessages.adminRolesProtected)}</Callout>
                    </div>
                    {rolesTable}
                  </>
                ) : (
                  usersView
                )}
              </TabPanel>
            ) : (
              usersView
            )}
          </>
        ) : null}
        {shownUser ? (
          <UserEditor
            key={`user-${session}`}
            open={editingUser !== null}
            target={shownUser}
            roles={data?.assignable ?? []}
            onClose={() => setEditingUser(null)}
            onSaved={() =>
              saved(intl.formatMessage(sectionMessages.userSaved), intl.formatMessage(sectionMessages.userSavedBody))
            }
          />
        ) : null}
        {shownRole ? (
          <RoleEditor
            key={`role-${session}`}
            open={editingRole !== null}
            target={shownRole}
            permissions={data?.permissions ?? []}
            onClose={() => setEditingRole(null)}
            onSaved={() =>
              saved(intl.formatMessage(sectionMessages.roleSaved), intl.formatMessage(sectionMessages.roleSavedBody))
            }
          />
        ) : null}
        <Modal
          open={deleting !== null}
          role="alertdialog"
          size="sm"
          title={intl.formatMessage(sectionMessages.deleteTitle, { name: shownDelete?.name ?? '' })}
          dismissOnBackdrop={false}
          onClose={() => {
            if (!busy) cancelDelete();
          }}
          footer={
            <>
              <Button size="lg" disabled={busy} onClick={cancelDelete}>
                {intl.formatMessage(sectionMessages.cancel)}
              </Button>
              <Button
                variant="danger-primary"
                size="lg"
                disabled={shownDelete?.kind === 'user' && !deletePassword}
                pending={busy}
                pendingLabel={intl.formatMessage(sectionMessages.deleting)}
                onClick={() => void confirmDelete()}
              >
                {intl.formatMessage(
                  shownDelete?.kind === 'role' ? sectionMessages.deleteRole : sectionMessages.deleteUser,
                )}
              </Button>
            </>
          }
        >
          <p className="v2-users-text">
            {intl.formatMessage(
              shownDelete?.kind === 'role' ? sectionMessages.deleteRoleNote : sectionMessages.deleteUserNote,
            )}
          </p>
          {shownDelete?.kind === 'user' ? (
            <form
              onSubmit={(e) => {
                e.preventDefault();
                void confirmDelete();
              }}
            >
              <Field
                label={intl.formatMessage(sectionMessages.currentPassword)}
                help={intl.formatMessage(sectionMessages.currentPasswordHelp)}
              >
                <PasswordInput
                  value={deletePassword}
                  required
                  disabled={busy}
                  autoComplete="current-password"
                  toggleLabel={intl.formatMessage(sectionMessages.showCurrentPassword)}
                  onChange={(e) => setDeletePassword(e.target.value)}
                />
              </Field>
            </form>
          ) : null}
          <Collapse show={!!deleteError}>
            {deleteError ? (
              <Callout tone="alert" role="alert">
                {deleteError}
              </Callout>
            ) : null}
          </Collapse>
        </Modal>
      </Card>
    </>
  );
}
