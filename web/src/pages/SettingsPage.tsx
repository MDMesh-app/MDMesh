import { defineMessages, useIntl } from 'react-intl';
import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { useAuth } from '../auth/AuthContext';
import type { AuthUser } from '../api/auth';
import { API_BASE } from '../api/client';
import { getCustomerEnrollmentConfiguration } from '../api/enroll';
import { listConfigurations, type ConfigurationSummary } from '../api/configurations';
import type { UpdateStatus } from '../api/updates';
import { getManagementCapabilities, managementError, type ManagementCapabilities } from '../api/users';
import { getServiceCustomerPlan, getSharedOperatingProfile, updateSharedOperatingProfile, type ServiceCustomer, type SharedOperatingProfile } from '../api/serviceCustomers';
import { useTheme, type ThemePreference } from '../ui/theme';
import { paths } from '../routes';
import {
  Button,
  Card,
  CardHeader,
  ErrorState,
  KeyValueList,
  PageHeader,
  SectionLayout,
  SectionNav,
  Segmented,
  Select,
  LinkButton,
  Field,
  Modal,
  PasswordInput,
} from '../ui';
import { ChangePasswordModal } from './settings/ChangePasswordModal';
import { UsersSection } from './settings/UsersSection';
import { DeviceGroupsSection } from './settings/DeviceGroupsSection';
import { useTrustedCustomers } from '../data/useTrustedCustomers';
import { useSupervisor } from '../data/useSupervisor';
import { updatesNavMeta } from '../data/updateStatus';
import { AGENT_ROLLOUT_ACCESS, CORE_ACTION_ACCESS } from '../ext/core/access';
import { CORE_SETTINGS, CoreSettingsProvider } from '../ext/core/settings';
import { useSettingsSections, type SectionMeta } from '../ext/hosts/SettingsSections';
import { usePermission } from '../ext/permissions';
import { rolloutActive, useActiveRollout, useConnection, type Connection } from './settings/hooks';
import { RolloutSection } from './settings/RolloutSection';
import { UpdatesSection } from './settings/UpdatesSection';
import { useWhatsNew } from '../whatsnew/WhatsNew';
import './SettingsPage.css';

const sharedMessages = defineMessages({
  agentRollout: { id: 'settings.shared.agentRollout', defaultMessage: 'Agent rollout' },
  rolloutCustomer: { id: 'settings.shared.rolloutCustomer', defaultMessage: 'Rollout customer' },
  chooseRolloutCustomer: { id: 'settings.shared.chooseRolloutCustomer', defaultMessage: 'Choose a customer' },
  noRolloutCustomers: { id: 'settings.shared.noRolloutCustomers', defaultMessage: 'No active customers available.' },
  trustedFamily: { id: "settings.shared.trustedFamily", defaultMessage: "Trusted family" },
  serviceProvider: { id: "settings.shared.serviceProvider", defaultMessage: "Service provider" },
  resolveTheRemainingPlatformOwned: { id: "settings.shared.resolveTheRemainingPlatformOwned", defaultMessage: "Resolve the remaining platform-owned devices before promoting." },
  devicePlan: { id: "settings.shared.devicePlan", defaultMessage: "Device plan" },
  userPlan: { id: "settings.shared.userPlan", defaultMessage: "User plan" },
  personalAppPlan: { id: "settings.shared.personalAppPlan", defaultMessage: "Personal app plan" },
  storagePlan: { id: "settings.shared.storagePlan", defaultMessage: "Storage plan" },
  operatingProfile: { id: "settings.shared.operatingProfile", defaultMessage: "Operating profile" },
  reviewPromotion: { id: "settings.shared.reviewPromotion", defaultMessage: "Review promotion" },
  activeProfile: { id: "settings.shared.activeProfile", defaultMessage: "Active profile" },
  trustedFamilyGivesTheSuperadmin: { id: "settings.shared.trustedFamilyGivesTheSuperadmin", defaultMessage: "Trusted family gives the superadmin full family-management access. Service provider isolates customer data from the platform operator. A promotion to service provider is permanent." },
  noConfigurationsAvailable: { id: "settings.shared.noConfigurationsAvailable", defaultMessage: "No configurations available." },
  yourCustomerSDefaultYou: { id: "settings.shared.yourCustomerSDefaultYou", defaultMessage: "Your customer’s default. You can choose another configuration on Enroll." },
  noAccessibleDefaultConfiguration: { id: "settings.shared.noAccessibleDefaultConfiguration", defaultMessage: "No accessible default configuration" },
  reviewServiceProviderPromotion: { id: "settings.shared.reviewServiceProviderPromotion", defaultMessage: "Review service-provider promotion" },
  promotionPreservesCustomersDevicesConfigurations: { id: "settings.shared.promotionPreservesCustomersDevicesConfigurations", defaultMessage: "Promotion preserves customers, devices, configurations, applications, and quotas, but permanently changes who may access them. The platform superadmin can no longer use trusted-family access to customer operational data. All sessions end, and supported upgrades or database restores must preserve service-provider mode. Returning to trusted-family is unsupported; it requires a deliberate destructive rebuild and device re-enrollment." },
  cancel: { id: "settings.shared.cancel", defaultMessage: "Cancel" },
  continueToFinalConfirmation: { id: "settings.shared.continueToFinalConfirmation", defaultMessage: "Continue to final confirmation" },
  iUnderstandThatThisServer: { id: "settings.shared.iUnderstandThatThisServer", defaultMessage: "I understand that this server cannot return to trusted-family mode." },
  finalPromotionConfirmation: { id: "settings.shared.finalPromotionConfirmation", defaultMessage: "Final promotion confirmation" },
  thisCannotBeUndoneThrough: { id: "settings.shared.thisCannotBeUndoneThrough", defaultMessage: "This cannot be undone through the console, API, supported upgrade, or supported database restore. Customer data is retained, but every console and API session ends immediately. Type PROMOTE and enter your superadmin password to seal this server as a service provider." },
  promoting: { id: "settings.shared.promoting", defaultMessage: "Promoting…" },
  promoteAndSignOut: { id: "settings.shared.promoteAndSignOut", defaultMessage: "Promote and sign out" },
  typePromoteToConfirm: { id: "settings.shared.typePromoteToConfirm", defaultMessage: "Type PROMOTE to confirm" },
  thisExactConfirmationIsRequired: { id: "settings.shared.thisExactConfirmationIsRequired", defaultMessage: "This exact confirmation is required by the server." },
  yourCurrentPassword: { id: "settings.shared.yourCurrentPassword", defaultMessage: "Your current password" },
  requiredToPermanentlyTightenThe: { id: "settings.shared.requiredToPermanentlyTightenThe", defaultMessage: "Required to permanently tighten the Shared-install authority boundary." },
});

/** Section ids, also the anchors other pages link to (ext/core/settings.tsx). */
const S = CORE_SETTINGS;

/** Per-browser default enrollment configuration (read by Enroll). The server keeps no default. */
const DEFAULT_CONFIG_KEY = 'mdmesh-default-config';
/** Build-time console version (Docker images set it; source and dev builds don't). */
const CONSOLE_VERSION = (import.meta.env.VITE_APP_VERSION as string | undefined) || null;

const THEME_OPTIONS: ReadonlyArray<{ value: ThemePreference; label: string }> = [
  { value: 'light', label: 'Light' },
  { value: 'dark', label: 'Dark' },
  { value: 'system', label: 'Match system' },
];

function roleLabel(u: AuthUser | null): string {
  if (!u) return '—';
  if (u.superAdmin || u.userRole?.superAdmin) return 'Super admin';
  if (u.userRole?.id === 2) return 'Admin';
  if (u.userRole?.id === 3) return 'User';
  // A custom role keeps its name when it is plain text; the seeded names are Russian (Headwind's seed).
  const name = u.userRole?.name?.trim();
  if (name && /^[\x20-\x7E]+$/.test(name)) return name;
  return u.userRole ? 'Custom role' : '—';
}

function readDefaultConfig(): string {
  try {
    return localStorage.getItem(DEFAULT_CONFIG_KEY) ?? '';
  } catch {
    return '';
  }
}

/** The address admins use: the API base when it is absolute (split deployments), else this page's origin. */
function serverAddress(): string {
  if (/^https?:\/\//i.test(API_BASE)) {
    try {
      return new URL(API_BASE).origin;
    } catch {
      return API_BASE;
    }
  }
  return window.location.origin;
}

/** "0.3.3" when server and console agree; both when they differ (a console reload pending, or a dev build). */
function versionLine(s: UpdateStatus | null): string | null {
  const server = s?.current || null;
  if (server && CONSOLE_VERSION && CONSOLE_VERSION !== server) return `server ${server} · console ${CONSOLE_VERSION}`;
  return server ?? (CONSOLE_VERSION ? `console ${CONSOLE_VERSION}` : null);
}

function ConnectionValue({ conn, onRetry }: { conn: Connection; onRetry: () => void }) {
  if (conn.state === 'checking') {
    return (
      <span className="v2-settings-conn">
        <span className="v2-settings-conn__dot is-idle" aria-hidden="true" />
        Checking…
      </span>
    );
  }
  if (conn.state === 'down') {
    return (
      <span className="v2-settings-conn">
        <span className="v2-settings-conn__dot is-alert" aria-hidden="true" />
        Unreachable
        <LinkButton onClick={onRetry}>Retry</LinkButton>
      </span>
    );
  }
  return (
    <span className="v2-settings-conn">
      <span className="v2-settings-conn__dot is-ok" aria-hidden="true" />
      Connected · {conn.ms} ms
    </span>
  );
}

/** Settings. Replaces the classic pages/SettingsPage.tsx + components/RolloutPanel.tsx. */
export function SettingsPage() {
  const intl = useIntl();
  const { user, signOut } = useAuth();
  const platformOnly = user?.platformOnly === true;
  const { preference, setPreference } = useTheme();
  const sup = useSupervisor(5 * 60 * 1000);
  const showRollout = usePermission(AGENT_ROLLOUT_ACCESS);
  const trustedRollout = showRollout && user?.serviceMode === true && user.superAdmin === true;
  const [rolloutOwner, setRolloutOwner] = useState('');
  const { customers: rolloutCustomers, error: rolloutCustomersError } = useTrustedCustomers(trustedRollout);
  const rolloutCustomerId = trustedRollout
    ? rolloutCustomers?.find((customer) => String(customer.id) === rolloutOwner)?.id
    : undefined;
  const rolloutReady = !trustedRollout || rolloutCustomerId !== undefined;
  const ro = useActiveRollout(showRollout && rolloutReady, rolloutCustomerId);
  const { conn, recheck } = useConnection();
  const [pwOpen, setPwOpen] = useState(false);
  const [pwSession, setPwSession] = useState(0);
  const [configs, setConfigs] = useState<ConfigurationSummary[] | null>(null);
  const [configsErr, setConfigsErr] = useState(false);
  const [configsRetry, setConfigsRetry] = useState(0);
  const [defaultConfig, setDefaultConfig] = useState<string>(readDefaultConfig);
  // Enrolling writes to devices (ext/core/access.ts).
  const canEnroll = usePermission(CORE_ACTION_ACCESS.editDevices);
  // Users & roles shows once the server says this account administers users (ext/core/access.ts manageUsers).
  const mayAdminister = usePermission(CORE_ACTION_ACCESS.manageUsers);
  const [management, setManagement] = useState<{
    user: AuthUser;
    capabilities: ManagementCapabilities | null;
    error: string;
  } | null>(null);
  const [managementRetry, setManagementRetry] = useState(0);
  const [servicePlan, setServicePlan] = useState<ServiceCustomer | null>(null);
  const [operatingProfile, setOperatingProfile] = useState<SharedOperatingProfile | null>(null);
  const [platformDeviceCount, setPlatformDeviceCount] = useState(0);
  const [profileReviewOpen, setProfileReviewOpen] = useState(false);
  const [profileAcknowledged, setProfileAcknowledged] = useState(false);
  const [profileTarget, setProfileTarget] = useState<SharedOperatingProfile | null>(null);
  const [profileConfirmation, setProfileConfirmation] = useState('');
  const [profilePassword, setProfilePassword] = useState('');
  const [profileBusy, setProfileBusy] = useState(false);
  const [profileError, setProfileError] = useState('');
  useEffect(() => {
    if (!mayAdminister || !user) return;
    const controller = new AbortController();
    getManagementCapabilities(controller.signal).then(
      (capabilities) => {
        if (!controller.signal.aborted) setManagement({ user, capabilities, error: '' });
      },
      (error) => {
        if (!controller.signal.aborted) setManagement({ user, capabilities: null, error: managementError(error) });
      },
    );
    return () => controller.abort();
  }, [mayAdminister, user, managementRetry]);
  useEffect(() => {
    if (!user?.serviceMode || user.superAdmin) { setServicePlan(null); return; }
    let live = true;
    getServiceCustomerPlan().then((plan) => { if (live) setServicePlan(plan); }, () => { if (live) setServicePlan(null); });
    return () => { live = false; };
  }, [user?.serviceMode, user?.superAdmin]);
  useEffect(() => {
    if (!user?.serviceMode || !user.superAdmin) { setOperatingProfile(null); return; }
    let live = true;
    getSharedOperatingProfile().then((value) => {
      if (live) {
        setOperatingProfile(value.profile);
        setPlatformDeviceCount(value.platformDeviceCount ?? 0);
      }
    }, () => { if (live) setOperatingProfile(null); });
    return () => { live = false; };
  }, [user?.serviceMode, user?.superAdmin]);
  const administration = management?.user === user && mayAdminister ? management : null;
  const showUsers = administration?.capabilities?.users === true || !!administration?.error;
  const showDeviceGroups = user?.serviceMode === true && !user.superAdmin && administration?.capabilities?.users === true;
  const customerEnrollment = user?.serviceMode === true && !user.superAdmin;
  const showOperatingProfile = user?.serviceMode === true && user.superAdmin && operatingProfile !== null;

  useEffect(() => {
    if (platformOnly) return;
    let on = true;
    Promise.all([listConfigurations(), customerEnrollment ? getCustomerEnrollmentConfiguration() : null])
      .then(([list, enrollmentId]) => {
        if (!on) return;
        setConfigs([...list].sort((a, b) => a.name.localeCompare(b.name)));
        setDefaultConfig(customerEnrollment ? String(enrollmentId ?? '') : readDefaultConfig());
      })
      .catch(() => {
        if (!on) return;
        setConfigs([]);
        setConfigsErr(true);
      });
    return () => {
      on = false;
    };
  }, [configsRetry, customerEnrollment, platformOnly]);

  const retryConfigs = () => {
    setConfigs(null);
    setConfigsErr(false);
    setConfigsRetry((r) => r + 1);
  };

  const chooseDefault = (v: string) => {
    setDefaultConfig(v);
    try {
      if (v) localStorage.setItem(DEFAULT_CONFIG_KEY, v);
      else localStorage.removeItem(DEFAULT_CONFIG_KEY);
    } catch {
      /* storage unavailable: the choice lasts for this visit */
    }
  };

  const s = sup.status;
  const updMeta: SectionMeta = updatesNavMeta(s);
  // Core's sections and extensions' come from the registry (ext/core/settings.tsx); the page builds core's bodies.
  const { nav, sections } = useSettingsSections(
    {
      [S.updates]: updMeta,
      [S.agentRollout]: rolloutActive(ro.rollout) ? { meta: 'Running', metaTone: 'warn' } : {},
    },
    [
      ...(showUsers ? [] : [S.users]),
      ...(showDeviceGroups ? [] : [S.deviceGroups]),
      ...(showOperatingProfile ? [] : [S.operatingProfile]),
      ...(showRollout ? [] : [S.agentRollout]),
      ...(user?.serviceMode && user.superAdmin ? [S.enrollment] : []),
    ],
  );
  const sideNav = <SectionNav items={nav} aria-label="Settings sections" />;

  // A stored default whose configuration is gone shows as "No default".
  const known = configs === null || configs.some((c) => String(c.id) === defaultConfig);
  const version = versionLine(s);
  const profileName = operatingProfile === 'trusted-family' ? intl.formatMessage(sharedMessages.trustedFamily) : intl.formatMessage(sharedMessages.serviceProvider);
  const submitProfile = async () => {
    if (!profileTarget || !profilePassword || profileBusy) return;
    setProfileBusy(true); setProfileError('');
    try { await updateSharedOperatingProfile(profileTarget, profilePassword, profileConfirmation); window.location.assign(paths.login); }
    catch (error) {
      const message = (error as Error).message;
      setProfileError(message === 'error.service.profile.platform.devices'
        ? intl.formatMessage(sharedMessages.resolveTheRemainingPlatformOwned) : message);
    } finally { setProfileBusy(false); }
  };
  // What's new again, beside the version, when this console has notes for it.
  const whatsNew = useWhatsNew();
  const versionValue = whatsNew?.target ? (
    <span className="v2-settings-ver">
      {version ? <span className="v2-num">{version}</span> : null}
      <LinkButton onClick={whatsNew.open}>What’s new</LinkButton>
    </span>
  ) : (
    version
  );

  // Core's section bodies, which the contributions in ext/core/settings.tsx pick out.
  const core = {
    account: (
      <Card id={S.account} aria-labelledby={`${S.account}-title`} padding="rows" className="v2-settings-card">
        <CardHeader
          title="Account"
          titleId={`${S.account}-title`}
          spacing={8}
          actions={
            <>
              <Button
                size="sm"
                onClick={() => {
                  setPwSession((n) => n + 1);
                  setPwOpen(true);
                }}
                disabled={!user}
              >
                Change password
              </Button>
              <Button size="sm" onClick={() => void signOut()}>
                Sign out
              </Button>
            </>
          }
        />
        <KeyValueList
          variant="rows"
          items={[
            { key: 'name', label: 'Name', value: user?.name || user?.login || '—' },
            { key: 'login', label: 'Login', value: user?.login || '—' },
            { key: 'email', label: 'Email', value: user?.email || '—' },
            { key: 'role', label: 'Role', value: roleLabel(user) },
            ...(servicePlan ? [
              { key: 'plan-devices', label: intl.formatMessage(sharedMessages.devicePlan), value: `${servicePlan.deviceCount} / ${servicePlan.deviceLimit > 0 ? servicePlan.deviceLimit : 'Unlimited'}` },
              { key: 'plan-users', label: intl.formatMessage(sharedMessages.userPlan), value: `${servicePlan.userCount} / ${servicePlan.userLimit > 0 ? servicePlan.userLimit : 'Unlimited'}` },
              { key: 'plan-apps', label: intl.formatMessage(sharedMessages.personalAppPlan), value: servicePlan.applicationLimit > 0 ? String(servicePlan.applicationLimit) : 'Unlimited' },
              { key: 'plan-storage', label: intl.formatMessage(sharedMessages.storagePlan), value: servicePlan.sizeLimit > 0 ? `${servicePlan.sizeLimit} MiB` : 'Unlimited' },
            ] : []),
          ]}
        />
      </Card>
    ),
    users: administration?.capabilities?.users ? (
      <UsersSection capabilities={administration.capabilities} anchorId={S.users} headingId={`${S.users}-title`} />
    ) : administration?.error ? (
      <Card id={S.users} aria-labelledby={`${S.users}-title`} gap={12} className="v2-settings-card">
        <CardHeader title="Users & roles" titleId={`${S.users}-title`} />
        <ErrorState
          thing="users and roles"
          detail={administration.error}
          onRetry={() => setManagementRetry((r) => r + 1)}
        />
      </Card>
    ) : null,
    deviceGroups: showDeviceGroups ? <DeviceGroupsSection id={S.deviceGroups} /> : null,
    server: (
      <Card id={S.server} aria-labelledby={`${S.server}-title`} padding="rows" className="v2-settings-card">
        <CardHeader title="Server" titleId={`${S.server}-title`} spacing={8} />
        <KeyValueList
          variant="rows"
          items={[
            { key: 'conn', label: 'Connection', value: <ConnectionValue conn={conn} onRetry={recheck} /> },
            { key: 'addr', label: 'Address', value: serverAddress(), mono: true },
            ...(versionValue
              ? [{ key: 'ver', label: 'Server and console', value: <span className="v2-num">{versionValue}</span> }]
              : []),
            ...(s
              ? [
                  {
                    key: 'how',
                    label: 'Installed with',
                    value:
                      s.applySupported === false
                        ? 'Source or native installer, updated from the shell'
                        : 'Docker, can update itself',
                  },
                ]
              : []),
          ]}
        />
      </Card>
    ),
    operatingProfile: showOperatingProfile ? (
      <Card id={S.operatingProfile} aria-labelledby={`${S.operatingProfile}-title`} padding="rows" className="v2-settings-card">
        <CardHeader title={intl.formatMessage(sharedMessages.operatingProfile)} titleId={`${S.operatingProfile}-title`} spacing={8} actions={operatingProfile === 'trusted-family' ? <Button size="sm" onClick={() => { setProfileAcknowledged(false); setProfileReviewOpen(true); }}>{intl.formatMessage(sharedMessages.reviewPromotion)}</Button> : undefined} />
        <KeyValueList variant="rows" items={[{ key: 'profile', label: intl.formatMessage(sharedMessages.activeProfile), value: profileName }]} />
        <p className="v2-settings-pref__help">{intl.formatMessage(sharedMessages.trustedFamilyGivesTheSuperadmin)}</p>
      </Card>
    ) : null,
    updates: (
      <UpdatesSection id={S.updates} sup={sup} rolloutHref={showRollout ? `#${S.agentRollout}` : undefined} />
    ),
    agentRollout: showRollout ? (
      <>
        {trustedRollout ? (
          <Card id={rolloutReady ? undefined : S.agentRollout} className="v2-settings-card">
            {!rolloutReady ? <CardHeader title={intl.formatMessage(sharedMessages.agentRollout)} /> : null}
            <Field
              label={intl.formatMessage(sharedMessages.rolloutCustomer)}
              help={rolloutCustomersError || (rolloutCustomers?.length === 0
                ? intl.formatMessage(sharedMessages.noRolloutCustomers) : undefined)}
            >
              <Select value={rolloutOwner} disabled={!rolloutCustomers?.length}
                onChange={(event) => setRolloutOwner(event.target.value)}>
                <option value="">{intl.formatMessage(sharedMessages.chooseRolloutCustomer)}</option>
                {rolloutCustomers?.map((customer) => <option key={customer.id} value={customer.id}>{customer.name}</option>)}
              </Select>
            </Field>
          </Card>
        ) : null}
        {rolloutReady ? (
          <RolloutSection key={rolloutCustomerId ?? 'own'} id={S.agentRollout} ro={ro} status={s}
            statusLoaded={sup.loaded} customerId={rolloutCustomerId} />
        ) : null}
      </>
    ) : null,
    enrollment: user?.serviceMode && user.superAdmin ? null : (
      <Card id={S.enrollment} aria-labelledby={`${S.enrollment}-title`} padding="rows" className="v2-settings-card">
        <CardHeader
          title="Enrollment"
          titleId={`${S.enrollment}-title`}
          spacing={8}
          actions={canEnroll ? <Link to={paths.enroll}>Enroll a device</Link> : undefined}
        />
        <div className="v2-settings-pref">
          <div className="v2-settings-pref__text">
            <span id="v2-settings-default-config" className="v2-settings-pref__label">
              Default configuration
            </span>
            <span id="v2-settings-default-config-help" className="v2-settings-pref__help">
              {configsErr ? (
                <>
                  Couldn’t load configurations.{' '}
                  <LinkButton tone="inline" onClick={retryConfigs}>
                    Retry
                  </LinkButton>
                </>
              ) : configs && configs.length === 0 ? (
                customerEnrollment ? intl.formatMessage(sharedMessages.noConfigurationsAvailable) :
                  'No configurations yet. Once you create one, it can be the default here.'
              ) : customerEnrollment ? (
                intl.formatMessage(sharedMessages.yourCustomerSDefaultYou)
              ) : (
                'Pre-selected when you open Enroll. Saved in this browser only.'
              )}
            </span>
          </div>
          <Select
            className="v2-settings-pref__select"
            aria-labelledby="v2-settings-default-config"
            aria-describedby="v2-settings-default-config-help"
            value={known ? defaultConfig : ''}
            onChange={(e) => chooseDefault(e.target.value)}
            disabled={customerEnrollment || configs === null || configsErr}
          >
            <option value="">{customerEnrollment ? intl.formatMessage(sharedMessages.noAccessibleDefaultConfiguration) : 'No default'}</option>
            {(configs ?? []).map((c) => (
              <option key={c.id} value={String(c.id)}>
                {c.name}
              </option>
            ))}
          </Select>
        </div>
      </Card>
    ),
    appearance: (
      <Card id={S.appearance} aria-labelledby={`${S.appearance}-title`} padding="rows" className="v2-settings-card">
        <CardHeader title="Appearance" titleId={`${S.appearance}-title`} spacing={8} />
        <div className="v2-settings-pref">
          <div className="v2-settings-pref__text">
            <span id="v2-settings-theme" className="v2-settings-pref__label">
              Theme
            </span>
            <span id="v2-settings-theme-help" className="v2-settings-pref__help">
              Match system follows your computer&rsquo;s light or dark setting.
            </span>
          </div>
          <Segmented
            className="v2-settings-pref__control"
            aria-labelledby="v2-settings-theme"
            aria-describedby="v2-settings-theme-help"
            options={THEME_OPTIONS}
            value={preference}
            onChange={(v) => setPreference(v)}
          />
        </div>
      </Card>
    ),
  };

  return (
    <>
      <PageHeader title="Settings" subtitle="Your account, the server, updates and console preferences." />
      <CoreSettingsProvider parts={core}>
        <SectionLayout contentBasis={560} nav={sideNav} className="v2-settings-layout">
          {sections}
        </SectionLayout>
      </CoreSettingsProvider>

      <ChangePasswordModal key={pwSession} open={pwOpen} user={user} onClose={() => setPwOpen(false)} />
      <Modal open={profileReviewOpen} onClose={() => setProfileReviewOpen(false)} title={intl.formatMessage(sharedMessages.reviewServiceProviderPromotion)} description={intl.formatMessage(sharedMessages.promotionPreservesCustomersDevicesConfigurations)} dismissOnBackdrop={false} footer={<><Button size="lg" onClick={() => setProfileReviewOpen(false)}>{intl.formatMessage(sharedMessages.cancel)}</Button><Button size="lg" variant="danger-primary" disabled={!profileAcknowledged} onClick={() => { setProfileReviewOpen(false); setProfileConfirmation(''); setProfilePassword(''); setProfileTarget('service-provider'); }}>{intl.formatMessage(sharedMessages.continueToFinalConfirmation)}</Button></>}>
        {platformDeviceCount > 0 ? <ErrorState thing="promotion"
          detail={intl.formatMessage({ id: "settings.shared.resolveCountPluralOnePlatform", defaultMessage: "Resolve {count, plural, one {# platform-owned device} other {# platform-owned devices}} before promoting. Remove them or reset and enroll them under a customer." }, { count: platformDeviceCount })} /> : null}
        <label><input type="checkbox" disabled={platformDeviceCount > 0} checked={profileAcknowledged} onChange={(event) => setProfileAcknowledged(event.target.checked)} /> {intl.formatMessage(sharedMessages.iUnderstandThatThisServer)}</label>
      </Modal>
      <Modal open={profileTarget !== null} onClose={() => !profileBusy && setProfileTarget(null)} title={intl.formatMessage(sharedMessages.finalPromotionConfirmation)} description={intl.formatMessage(sharedMessages.thisCannotBeUndoneThrough)} dismissOnBackdrop={false} footer={<><Button size="lg" disabled={profileBusy} onClick={() => setProfileTarget(null)}>{intl.formatMessage(sharedMessages.cancel)}</Button><Button size="lg" variant="danger-primary" disabled={profileBusy || profileConfirmation !== 'PROMOTE' || !profilePassword} onClick={() => void submitProfile()}>{profileBusy ? intl.formatMessage(sharedMessages.promoting) : intl.formatMessage(sharedMessages.promoteAndSignOut)}</Button></>}>
        {profileError ? <ErrorState thing="operating profile" detail={profileError} /> : null}
        <Field label={intl.formatMessage(sharedMessages.typePromoteToConfirm)} help={intl.formatMessage(sharedMessages.thisExactConfirmationIsRequired)}><input value={profileConfirmation} autoComplete="off" onChange={(event) => setProfileConfirmation(event.target.value)} /></Field>
        <Field label={intl.formatMessage(sharedMessages.yourCurrentPassword)} help={intl.formatMessage(sharedMessages.requiredToPermanentlyTightenThe)}><PasswordInput value={profilePassword} autoComplete="current-password" onChange={(event) => setProfilePassword(event.target.value)} /></Field>
      </Modal>
    </>
  );
}
