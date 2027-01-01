import { useEffect, useId, useState, type ReactNode } from 'react';
import { defineMessages, FormattedMessage, useIntl, type NoMessageValues } from 'react-intl';
import { fetchCurrentUser } from '../../api/auth';
import {
  getUser,
  listAccessConfigurations,
  listGroups,
  managementError,
  saveUser,
  type AccessItem,
  type ManagedUser,
  type UserRole,
} from '../../api/users';
import {
  Badge,
  Button,
  Callout,
  Checkbox,
  Field,
  IconCheckSmall,
  IconConfigurations,
  IconDevices,
  IconLock,
  Input,
  Modal,
  PasswordInput,
  RuleList,
  useRuleMarks,
  Skeleton,
  cx,
  type Rule,
} from '../../ui';
import { MIN_LENGTH } from '../settings/ChangePasswordModal';

export function AccessPicker({
  label,
  icon,
  all,
  allLocked = false,
  allStored = false,
  onAll,
  items,
  selected,
  onSelect,
}: {
  label: string;
  icon?: ReactNode;
  all: boolean;
  /** The caller doesn't reach all of these themselves, so the server would refuse to grant it. */
  allLocked?: boolean;
  /** The account had "all" when the editor opened: keeping it is no grant, so it can be checked again. */
  allStored?: boolean;
  onAll: (all: boolean) => void;
  items: AccessItem[];
  selected: AccessItem[];
  onSelect: (items: AccessItem[]) => void;
}) {
  const intl = useIntl();
  const titleId = useId();
  const countId = useId();
  // Keep a selected item even if a list no longer returns it; editing a name must not silently broaden access.
  const choices = [...items, ...selected.filter((s) => !items.some((i) => i.id === s.id))];
  const allDisabled = allLocked && !all && !allStored;
  const badgeTone = all ? 'ink' : selected.length > 0 ? 'neutral' : 'idle';
  const badgeLabel = all
    ? intl.formatMessage(userEditorMessages.scopeAll)
    : selected.length > 0
      ? intl.formatMessage(userEditorMessages.scopeSelected, { count: selected.length })
      : intl.formatMessage(userEditorMessages.scopeNone);
  const footHelp = allDisabled
    ? intl.formatMessage(userEditorMessages.scopeCallerLimited)
    : !all && choices.length === 0
      ? intl.formatMessage(userEditorMessages.scopeEmpty, { kind: label.toLowerCase() })
      : !all && selected.length === 0
        ? intl.formatMessage(userEditorMessages.scopeNoneHelp)
        : null;
  return (
    <fieldset className="v2-users-scope" aria-labelledby={titleId} aria-describedby={countId}>
      <legend>
        <span id={titleId} className="v2-users-scope__title">
          {icon}
          <span>{label}</span>
        </span>
        <Badge id={countId} tone={badgeTone} size="xs" className="v2-users-scope__badge">
          {badgeLabel}
        </Badge>
      </legend>
      <div className={cx('v2-users-scope__all', !all && 'has-list')}>
        <Checkbox
          className={cx('v2-users-choice', 'v2-users-choice--all', all && 'is-on')}
          checked={all}
          // Never a checked box greyed out: a stored "all" can still be cleared, and checked again in the same edit
          disabled={allDisabled}
          onChange={(e) => onAll(e.target.checked)}
          label={`All ${label.toLowerCase()}`}
        />
      </div>
      {!all && choices.length > 0 ? (
        <div className="v2-users-choices">
          {choices.map((item) => {
            const on = selected.some((s) => s.id === item.id);
            return (
              <Checkbox
                key={item.id}
                className={cx('v2-users-choice', on && 'is-on')}
                checked={on}
                onChange={(e) =>
                  onSelect(e.target.checked ? [...selected, item] : selected.filter((s) => s.id !== item.id))
                }
                label={item.name}
              />
            );
          })}
        </div>
      ) : null}
      {footHelp ? (
        <div className="v2-users-scope__foot">
          <p className="v2-users-help">{footHelp}</p>
        </div>
      ) : null}
    </fieldset>
  );
}

/** Placeholder for the form while the account and its access options load. */
function FormSkeleton({ fields }: { fields: number }) {
  return (
    <div className="v2-users-loading" role="status">
      <span className="v2-visually-hidden">Loading the account and its access options</span>
      {Array.from({ length: fields }, (_, i) => (
        <div key={i} className="v2-users-loading__field" aria-hidden="true">
          <Skeleton width="25%" />
          <Skeleton height="control" />
        </div>
      ))}
    </div>
  );
}

/** Why Save user is greyed out. */
const userEditorBlockers = defineMessages({
  loading: { id: 'users.editor.blocked.loading', defaultMessage: 'The account is still loading.' },
  role: { id: 'users.editor.blocked.role', defaultMessage: 'Pick a role.' },
  password: { id: 'users.editor.blocked.password', defaultMessage: 'The password doesn’t meet the rules yet.' },
  currentPassword: { id: 'users.editor.blocked.currentPassword', defaultMessage: 'Enter your current password.' },
});

const userEditorMessages = defineMessages<
  Record<
    | 'description'
    | 'accountDetails'
    | 'accountHeading'
    | 'loginPlaceholder'
    | 'displayNamePlaceholder'
    | 'emailPlaceholder'
    | 'roleSection'
    | 'roleHelp'
    | 'roleFullAdmin'
    | 'roleStandard'
    | 'fleetAccess'
    | 'fleetScope'
    | 'fleetScopeHelp'
    | 'scopeAll'
    | 'scopeNone'
    | 'scopeCallerLimited'
    | 'scopeNoneHelp'
    | 'credentials'
    | 'confirmPasswordLabel'
    | 'confirmPasswordNewHelp'
    | 'confirmPasswordEditHelp',
    NoMessageValues
  > & {
    rolePermCount: { count: number };
    scopeSelected: { count: number };
    scopeEmpty: { kind: string };
  }
>({
  description: {
    id: 'users.editor.description',
    defaultMessage: 'Configure account details, console permissions, and fleet scope.',
  },
  accountDetails: { id: 'users.editor.section.accountDetails', defaultMessage: 'Account details' },
  accountHeading: { id: 'users.editor.section.accountHeading', defaultMessage: 'Account' },
  loginPlaceholder: { id: 'users.editor.placeholder.login', defaultMessage: 'j.smith' },
  displayNamePlaceholder: { id: 'users.editor.placeholder.displayName', defaultMessage: 'Jordan Smith' },
  emailPlaceholder: { id: 'users.editor.placeholder.email', defaultMessage: 'jordan@company.com' },
  roleSection: { id: 'users.editor.section.role', defaultMessage: 'Role' },
  roleHelp: {
    id: 'users.editor.section.roleHelp',
    defaultMessage: 'Determines which console actions this account can perform.',
  },
  roleFullAdmin: { id: 'users.editor.role.fullAdmin', defaultMessage: 'Full administrative access' },
  rolePermCount: {
    id: 'users.editor.role.permCount',
    defaultMessage: '{count, plural, one {# permission} other {# permissions}}',
  },
  roleStandard: { id: 'users.editor.role.standard', defaultMessage: 'Standard console role' },
  fleetAccess: { id: 'users.editor.section.fleetAccess', defaultMessage: 'Fleet access' },
  fleetScope: { id: 'users.editor.section.fleetScope', defaultMessage: 'Fleet scope' },
  fleetScopeHelp: {
    id: 'users.editor.section.fleetScopeHelp',
    defaultMessage: 'Choose which device groups and configurations this account can see.',
  },
  scopeAll: { id: 'users.editor.scope.all', defaultMessage: 'All' },
  scopeNone: { id: 'users.editor.scope.none', defaultMessage: 'None' },
  scopeSelected: { id: 'users.editor.scope.selected', defaultMessage: '{count} selected' },
  scopeCallerLimited: {
    id: 'users.editor.scope.callerLimited',
    defaultMessage: 'Your own access is limited, so you can give only what you have.',
  },
  scopeNoneHelp: {
    id: 'users.editor.scope.noneHelp',
    defaultMessage: 'With none selected, this account reaches none.',
  },
  scopeEmpty: {
    id: 'users.editor.scope.empty',
    defaultMessage: 'No {kind} to choose from.',
  },
  credentials: { id: 'users.editor.section.credentials', defaultMessage: 'Credentials' },
  confirmPasswordLabel: { id: 'users.editor.confirmPassword.label', defaultMessage: 'Confirm with your password' },
  confirmPasswordNewHelp: {
    id: 'users.editor.confirmPassword.newHelp',
    defaultMessage: 'Required to authorize creating a new account.',
  },
  confirmPasswordEditHelp: {
    id: 'users.editor.confirmPassword.editHelp',
    defaultMessage: 'Required to change another account’s email or password.',
  },
});

export function UserEditor({
  open = true,
  target,
  roles,
  onClose,
  onSaved,
}: {
  /** False while it animates closed (the caller keeps it mounted). */
  open?: boolean;
  target: ManagedUser | 'new';
  roles: UserRole[];
  onClose: () => void;
  onSaved: () => void;
}) {
  const intl = useIntl();
  const [draft, setDraft] = useState<ManagedUser | null>(
    target === 'new'
      ? {
          login: '',
          name: '',
          email: '',
          userRole: { name: '', permissions: [] },
          // Nothing until chosen: "all" is a deliberate choice, and one the server refuses a limited admin
          allDevicesAvailable: false,
          allConfigAvailable: false,
          groups: [],
          configurations: [],
        }
      : null,
  );
  // The draft as opened or loaded: any edit replaces it, so a draft that isn't this one is unsaved input.
  const [opened, setOpened] = useState(draft);
  const [groups, setGroups] = useState<AccessItem[]>([]);
  const [configs, setConfigs] = useState<AccessItem[]>([]);
  const [ready, setReady] = useState(false);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [password, setPassword] = useState('');
  const [confirmation, setConfirmation] = useState('');
  const marks = useRuleMarks();
  // The caller's own password, for the changes the server asks it for (see needsCurrentPassword)
  const [currentPassword, setCurrentPassword] = useState('');
  const [askCurrent, setAskCurrent] = useState(false);
  const [storedEmail, setStoredEmail] = useState('');
  const [callerLimited, setCallerLimited] = useState({ devices: false, configs: false });
  const [storedAll, setStoredAll] = useState({ devices: false, configs: false });
  const rulesId = useId();
  useEffect(() => {
    const controller = new AbortController();
    Promise.all([
      target === 'new' ? Promise.resolve(null) : getUser(target.id!, controller.signal),
      listGroups(controller.signal),
      listAccessConfigurations(controller.signal),
      // Only to grey out what the server would refuse: the editor opens without it, and the server still checks
      fetchCurrentUser(controller.signal).catch(() => null),
    ])
      .then(([user, g, c, caller]) => {
        if (controller.signal.aborted) return;
        // The caller's access as the server has it now, not as it was at sign-in. The lists hold only what they reach.
        const unlimited = !!(caller?.superAdmin || caller?.userRole?.superAdmin);
        setCallerLimited({
          devices: !unlimited && caller?.allDevicesAvailable === false,
          configs: !unlimited && caller?.allConfigAvailable === false,
        });
        if (user) {
          const loaded = { ...user, groups: user.groups ?? [], configurations: user.configurations ?? [] };
          setOpened(loaded);
          setDraft(loaded);
          setStoredEmail(user.email ?? '');
          setStoredAll({ devices: !!user.allDevicesAvailable, configs: !!user.allConfigAvailable });
        }
        setGroups(g ?? []);
        setConfigs(c ?? []);
        setReady(true);
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(managementError(e));
      });
    return () => controller.abort();
  }, [target]);
  const update = (patch: Partial<ManagedUser>) => setDraft((d) => d && { ...d, ...patch });
  // Change password's rules; an edit with both fields blank keeps the current password.
  const typed = password.length > 0 || confirmation.length > 0;
  const longEnough = password.length >= MIN_LENGTH;
  const matches = password === confirmation;
  const showRules = typed || target === 'new';
  const passwordValid = showRules ? longEnough && matches : true;
  // Creating an account takes the caller's own password, and so does changing another account's email (recovery links
  // go there) or password. askCurrent: the server asked for it anyway (the email changed meanwhile).
  const needsCurrentPassword =
    target === 'new' || typed || askCurrent || (draft?.email ?? '').trim() !== storedEmail.trim();
  const rules: Rule[] = [
    { key: 'len', label: `At least ${MIN_LENGTH} characters`, met: marks.mark('password', !!password, longEnough) },
    { key: 'match', label: 'Both passwords match', met: marks.mark('confirmation', !!confirmation, matches) },
  ];
  const blockedBy = !ready
    ? userEditorBlockers.loading
    : !draft?.userRole?.id
      ? userEditorBlockers.role
      : !passwordValid
        ? userEditorBlockers.password
        : needsCurrentPassword && !currentPassword
          ? userEditorBlockers.currentPassword
          : undefined;
  const saveBlocked = blockedBy ? <FormattedMessage {...blockedBy} /> : undefined;
  const submit = async () => {
    if (!draft || busy) return;
    setError('');
    if (!passwordValid) {
      setError(longEnough ? 'The passwords do not match.' : `Use a password of at least ${MIN_LENGTH} characters.`);
      return;
    }
    if (needsCurrentPassword && !currentPassword) {
      setError('Enter your current password.');
      return;
    }
    setBusy(true);
    try {
      await saveUser(draft, password, needsCurrentPassword ? currentPassword : '');
      onSaved();
    } catch (e) {
      if (e instanceof Error && e.message === 'error.password.wrong' && !needsCurrentPassword) {
        setAskCurrent(true);
        setError('Enter your current password to save this change.');
      } else {
        setError(managementError(e));
      }
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal
      open={open}
      size="lg"
      title={target === 'new' ? 'New user' : `Edit ${target.login}`}
      onClose={() => {
        if (!busy) onClose();
      }}
      dismissOnBackdrop={false}
      dirty={!busy && (draft !== opened || !!(password || confirmation || currentPassword))}
      description={intl.formatMessage(userEditorMessages.description)}
      footer={
        <>
          <Button size="lg" disabled={busy} onClick={onClose}>
            Cancel
          </Button>
          <Button
            size="lg"
            variant="primary"
            type="submit"
            form="user-form"
            disabled={!!saveBlocked}
            disabledReason={saveBlocked}
            pending={busy}
            pendingLabel="Saving"
          >
            Save user
          </Button>
        </>
      }
    >
      {error && (
        <Callout tone="alert" role="alert">
          {error}
        </Callout>
      )}
      {!ready || !draft ? (
        error ? null : <FormSkeleton fields={4} />
      ) : (
        <form
          id="user-form"
          className="v2-users-form"
          onKeyDown={marks.onEnter}
          onSubmit={(e) => {
            e.preventDefault();
            void submit();
          }}
        >
          <fieldset disabled={busy} className="v2-users-fields">
            <section className="v2-user-section" aria-label={intl.formatMessage(userEditorMessages.accountDetails)}>
              <div className="v2-user-section__head">
                <h3 className="v2-user-section__title">{intl.formatMessage(userEditorMessages.accountHeading)}</h3>
              </div>
              <div className="v2-user-grid">
                <Field label="Login">
                  <Input
                    value={draft.login}
                    required
                    maxLength={30}
                    placeholder={intl.formatMessage(userEditorMessages.loginPlaceholder)}
                    autoComplete="off"
                    onChange={(e) => update({ login: e.target.value })}
                  />
                </Field>
                <Field label="Display name">
                  <Input
                    value={draft.name ?? ''}
                    maxLength={50}
                    placeholder={intl.formatMessage(userEditorMessages.displayNamePlaceholder)}
                    onChange={(e) => update({ name: e.target.value })}
                  />
                </Field>
                <Field label="Email" className="v2-user-grid__span">
                  <Input
                    type="email"
                    maxLength={50}
                    placeholder={intl.formatMessage(userEditorMessages.emailPlaceholder)}
                    value={draft.email ?? ''}
                    onChange={(e) => update({ email: e.target.value })}
                  />
                </Field>
              </div>
            </section>

            <section className="v2-user-section" aria-label={intl.formatMessage(userEditorMessages.roleSection)}>
              <div className="v2-user-section__head">
                <h3 className="v2-user-section__title">{intl.formatMessage(userEditorMessages.roleSection)}</h3>
                <span className="v2-users-help">{intl.formatMessage(userEditorMessages.roleHelp)}</span>
              </div>
              <div className="v2-role-cards" role="radiogroup" aria-label={intl.formatMessage(userEditorMessages.roleSection)}>
                {roles.map((r) => {
                  const active = draft.userRole?.id === r.id;
                  const permCount = r.permissions?.length ?? 0;
                  const summary = r.superAdmin
                    ? intl.formatMessage(userEditorMessages.roleFullAdmin)
                    : permCount > 0
                      ? intl.formatMessage(userEditorMessages.rolePermCount, { count: permCount })
                      : intl.formatMessage(userEditorMessages.roleStandard);
                  return (
                    <button
                      key={r.id}
                      type="button"
                      role="radio"
                      aria-checked={active}
                      className={cx('v2-role-card', active && 'is-active')}
                      onClick={() => update({ userRole: r })}
                    >
                      <span className="v2-role-card__body">
                        <span className="v2-role-card__name">{r.name}</span>
                        <span className="v2-role-card__meta">{summary}</span>
                      </span>
                      <span className="v2-role-card__mark" aria-hidden="true">
                        {active ? <IconCheckSmall /> : null}
                      </span>
                    </button>
                  );
                })}
              </div>
            </section>

            <section className="v2-user-section" aria-label={intl.formatMessage(userEditorMessages.fleetAccess)}>
              <div className="v2-user-section__head">
                <h3 className="v2-user-section__title">{intl.formatMessage(userEditorMessages.fleetScope)}</h3>
                <span className="v2-users-help">{intl.formatMessage(userEditorMessages.fleetScopeHelp)}</span>
              </div>
              <div className="v2-user-scopes">
                <AccessPicker
                  label="Device groups"
                  icon={<IconDevices size={14} />}
                  all={draft.allDevicesAvailable}
                  allLocked={callerLimited.devices}
                  allStored={storedAll.devices}
                  onAll={(allDevicesAvailable) => update({ allDevicesAvailable })}
                  items={groups}
                  selected={draft.groups}
                  onSelect={(groups) => update({ groups })}
                />
                <AccessPicker
                  label="Configurations"
                  icon={<IconConfigurations size={14} />}
                  all={draft.allConfigAvailable}
                  allLocked={callerLimited.configs}
                  allStored={storedAll.configs}
                  onAll={(allConfigAvailable) => update({ allConfigAvailable })}
                  items={configs}
                  selected={draft.configurations}
                  onSelect={(configurations) => update({ configurations })}
                />
              </div>
            </section>

            <section className="v2-user-section" aria-label={intl.formatMessage(userEditorMessages.credentials)}>
              <div className="v2-user-section__head">
                <h3 className="v2-user-section__title">{intl.formatMessage(userEditorMessages.credentials)}</h3>
                <span className="v2-users-help">
                  {target === 'new'
                    ? 'The server’s password reset policy applies at first sign-in.'
                    : 'Leave blank to keep the current password. Changing it ends active sessions.'}
                </span>
              </div>
              <div className="v2-user-grid">
                <Field label={target === 'new' ? 'Password' : 'New password'}>
                  <PasswordInput
                    value={password}
                    required={target === 'new'}
                    autoComplete="new-password"
                    onChange={(e) => setPassword(e.target.value)}
                    onBlur={() => marks.leave('password')}
                  />
                </Field>
                <Field label="Confirm password">
                  <PasswordInput
                    value={confirmation}
                    required={!!password}
                    autoComplete="new-password"
                    toggleLabel="Show password confirmation"
                    aria-describedby={showRules ? rulesId : undefined}
                    onChange={(e) => setConfirmation(e.target.value)}
                    onBlur={() => marks.leave('confirmation')}
                  />
                </Field>
              </div>
              {showRules && <RuleList id={rulesId} rules={rules} />}
            </section>

            {needsCurrentPassword && (
              <div className="v2-user-verify">
                <Field
                  label={
                    <span className="v2-user-verify__label">
                      <IconLock size={14} />
                      {intl.formatMessage(userEditorMessages.confirmPasswordLabel)}
                    </span>
                  }
                  help={intl.formatMessage(
                    target === 'new' ? userEditorMessages.confirmPasswordNewHelp : userEditorMessages.confirmPasswordEditHelp,
                  )}
                >
                  <PasswordInput
                    value={currentPassword}
                    required
                    autoComplete="current-password"
                    toggleLabel="Show your current password"
                    onChange={(e) => setCurrentPassword(e.target.value)}
                  />
                </Field>
              </div>
            )}
          </fieldset>
        </form>
      )}
    </Modal>
  );
}
