import { useCallback, useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import { defineMessage, defineMessages, FormattedMessage, useIntl, type IntlShape, type MessageDescriptor } from 'react-intl';
import { Link, useParams, useSearchParams } from 'react-router';
import {
  configReachMessages,
  extensionErrorsOf,
  getConfiguration,
  getConfigurationApps,
  saveConfiguration,
  type ConfigApp,
  type Configuration,
} from '../api/configurations';
import { ApiError } from '../api/client';
import { commitUpload, listApplications, uploadRawFile, type Application } from '../api/applications';
import {
  KIOSK_IMAGE_AGENT,
  kioskImageContentId,
  kioskImageErrorText,
  kioskImageProblem,
  kioskImageUploadName,
  normalizeKioskImage,
} from '../data/kioskBackground';
import { getSyncSummary, type ConfigSyncSummary } from '../api/configSync';
import {
  CONFIG_FIELDS,
  deepEqual,
  GROUP_NOTES,
  GROUP_ORDER,
  LEGACY_FIELDS,
  PRIMARY_FIELDS,
  readConfigField,
  writeConfigField,
  type FieldDef,
  type FieldReplacement,
} from '../data/configFields';
import {
  affectedDeviceCount,
  cloneForNew,
  exitPinProblem,
  hasDefaultPin,
  hasLegacyPin,
  hasNoPin,
  isLocked,
  locationServicesAction,
} from '../data/configurationRules';
import { configuredKiosk } from '../data/kiosk';
import { kioskAffectingChanges } from '../data/kioskChanges';
import { manageableAppPermissions, managedAppPermissionLabel } from '../data/managedAppPermissions';
import {
  Badge,
  Breadcrumb,
  Button,
  ButtonLink,
  Callout,
  Card,
  CardHeader,
  ChangedChip,
  Disclosure,
  EmptyState,
  ErrorState,
  FieldRow,
  IconChevronDown,
  IconConfigurations,
  IconCopy,
  IconInfo,
  IconLockSmall,
  IconPlus,
  IconTrash,
  IconWarning,
  Input,
  PageHeader,
  PolicyHazardBanner,
  SectionLayout,
  SectionNav,
  Segmented,
  Select,
  Skeleton,
  SkeletonFacts,
  StickySaveBar,
  Textarea,
  useAttempt,
  useLeaveGuard,
  useToast,
} from '../ui';
import { FOCUSABLE } from '../ui/focusPlace';
import { revealAndFocus, scrollToProblem } from '../ui/scrollToProblem';
import { CORE_ACTION_ACCESS, CORE_PAGE_ACCESS } from '../ext/core/access';
import { CoreConfigProvider, type CoreConfigSection } from '../ext/core/config';
import { useConfigSections, type ConfigSectionMeta } from '../ext/hosts/ConfigSections';
import { NoAccess } from '../ext/hosts/RoutePage';
import { usePermission } from '../ext/permissions';
import { paths } from '../routes';
import { AssignedApps } from './configurations/AssignedApps';
import { ConfigBandHeader } from './configurations/ConfigBandHeader';
import { DeviceBrandingPreview } from './configurations/DeviceBrandingPreview';
import { PasswordPolicyControls } from './configurations/PasswordPolicyControls';
import { PrivateDnsControls } from './configurations/PrivateDnsControls';
import { SystemUpdateSection } from './configurations/SystemUpdateSection';
import { SystemSettingsControls } from './configurations/SystemSettingsControls';
import { TriStateMatrix, type TriStateMatrixItem } from './configurations/TriStateMatrix';
import {
  hasPasswordKeyguardConflict,
  passwordPolicyChanged,
  readPasswordPolicy,
  validatePasswordPolicyInput,
  writePasswordPolicy,
} from '../data/passwordPolicy';
import {
  privateDnsChanged,
  readPrivateDnsPolicy,
  validatePrivateDnsPolicy,
  writePrivateDnsPolicy,
} from '../data/privateDnsPolicy';
import {
  readSystemUpdatePolicy,
  systemUpdateChanged,
  validateSystemUpdatePolicy,
  writeSystemUpdatePolicy,
} from '../data/systemUpdatePolicy';
import {
  readSystemSettingsPolicy,
  systemSettingsChanged,
  validateSystemSettingsPolicy,
  writeSystemSettingsPolicy,
} from '../data/systemSettingsPolicy';
import {
  kioskTitleChanged,
  organizationFieldChanged,
  organizationPolicyChanged,
  readKioskTitle,
  readKioskTitleMode,
  readNormalizedKioskTitle,
  readOrganizationPolicy,
  validateKioskTitle,
  validateOrganizationPolicy,
  writeKioskTitle,
  writeOrganizationField,
  writeOrganizationPolicy,
  type KioskTitleMode,
  type OrganizationFieldKey,
  type TextProblem,
} from '../data/organizationPolicy';
import { KioskBackgroundField, KioskBackgroundHow, hostedPath, useKioskBackgroundInfo } from './configurations/KioskBackground';
import { KioskBackgroundPreview } from './configurations/KioskPreview';
import { LiveKioskPolicyPreview } from './configurations/LiveKioskPolicyPreview';
import { kioskColours, type FitMode } from '../data/kioskScrim';
import { KioskPlacement } from './configurations/KioskPlacement';
import { KioskGallery } from './configurations/KioskGallery';
import { AgentTag, AppSelect, FieldControl, FieldMore, MinApiTag } from './configurations/controls';
import {
  extrasUnchecked,
  parseExtraQrParameters,
  qrParametersLeftOut,
  QR_EXTRA_PREFIX,
  storedQrParameters,
} from '../enroll/provisioning';
import {
  AppPickerModal,
  CopyConfigModal,
  DeleteConfigModal,
  duplicateName,
  KioskConfirmModal,
  trimName,
} from './configurations/modals';
import { devicesBlockingDelete, plural, usedByLine, wipedOnly, wipedOnlyLine } from './configurations/sync';
import { WATCH_MS, type ConfigWatch } from './configurations/watch';
import './ConfigEditorPage.css';
import { apiErrorText } from '../api/errorText';

const qrInvalid = defineMessages({
  note: { id: 'configEditor.enrollment.qrInvalid', defaultMessage: 'Not one JSON object yet. Fix it to save.' },
  stored: {
    id: 'configEditor.enrollment.qrInvalidStored',
    defaultMessage: "Not one JSON object, so the Enroll page's code leaves it out. It is kept as it is until it is fixed.",
  },
  toastTitle: { id: 'configEditor.enrollment.qrInvalidTitle', defaultMessage: 'Check the Extra QR parameters' },
  toastBody: {
    id: 'configEditor.enrollment.qrInvalidBody',
    defaultMessage: 'They are not one JSON object, with values JSON can hold: fix them, or clear the field.',
  },
});
const qrUnused = {
  wifi: defineMessage<{ keys: string }>({
    id: 'configEditor.enrollment.qrUnusedWifi',
    defaultMessage: "{keys}: left out of the Enroll page's code. Wi-Fi comes from the setup Wi-Fi above and the Enroll page.",
  }),
  protected: defineMessage<{ keys: string }>({
    id: 'configEditor.enrollment.qrUnusedProtected',
    defaultMessage: "{keys}: left out of the Enroll page's code. MDMesh decides these itself: the agent, how it enrolls, and its setup defaults.",
  }),
  unsupported: defineMessage<{ keys: string }>({
    id: 'configEditor.enrollment.qrUnusedUnsupported',
    defaultMessage: "{keys}: left out of the Enroll page's code. A provisioning entry is named android.app.extra.NAME, in capitals.",
  }),
  invalid: defineMessage<{ keys: string }>({
    id: 'configEditor.enrollment.qrUnusedInvalid',
    defaultMessage: "{keys}: left out of the Enroll page's code. The value isn't one this entry takes.",
  }),
};
const kioskFolded = defineMessage<{ count: number }>({
  id: 'configEditor.kiosk.folded',
  defaultMessage: 'Kiosk mode is off, so {count, plural, one {# kiosk setting doesn’t} other {# kiosk settings don’t}} apply',
});
const kioskFold = defineMessages({
  turnOn: { id: 'configEditor.kiosk.turnOn', defaultMessage: 'Turn on kiosk mode' },
  show: { id: 'configEditor.kiosk.show', defaultMessage: 'Show them' },
  hide: { id: 'configEditor.kiosk.hide', defaultMessage: 'Hide them' },
});
const updatesInvalid = defineMessages({
  navMeta: { id: 'configEditor.updates.navInvalid', defaultMessage: 'Check updates' },
  toastTitle: { id: 'configEditor.updates.invalidTitle', defaultMessage: 'Check OS updates' },
  toastBody: {
    id: 'configEditor.updates.invalidBody',
    defaultMessage: 'Fix the OS update window or freeze periods before saving.',
  },
});
const passwordPolicyInvalidMsg = defineMessages({
  navMeta: { id: 'configEditor.passwordPolicy.navInvalid', defaultMessage: 'Check security' },
  toastTitle: { id: 'configEditor.passwordPolicy.invalidTitle', defaultMessage: 'Check password policy' },
  toastBody: {
    id: 'configEditor.passwordPolicy.invalidBody',
    defaultMessage: 'Fix the passcode complexity or auto-lock timeout before saving.',
  },
  conflictTitle: { id: 'configEditor.passwordPolicy.conflictTitle', defaultMessage: 'Password policy conflict' },
  conflictBody: {
    id: 'configEditor.passwordPolicy.conflictBody',
    defaultMessage: 'Passcode complexity cannot be required while Device lock screen is blocked.',
  },
});
const privateDnsInvalidMsg = defineMessages({
  navMeta: { id: 'configEditor.privateDns.navInvalid', defaultMessage: 'Check network' },
  toastTitle: { id: 'configEditor.privateDns.invalidTitle', defaultMessage: 'Check Private DNS' },
  toastBody: {
    id: 'configEditor.privateDns.invalidBody',
    defaultMessage: 'Enter a valid DNS-over-TLS hostname before saving.',
  },
});
const systemInvalid = defineMessages({
  navMeta: { id: 'configEditor.system.navInvalid', defaultMessage: 'Check system' },
  toastTitle: { id: 'configEditor.system.invalidTitle', defaultMessage: 'Check system and display settings' },
  toastBody: {
    id: 'configEditor.system.invalidBody',
    defaultMessage: 'Fix the highlighted system or display values before saving.',
  },
});
const organizationMessages = defineMessages({
  subtitle: {
    id: 'configEditor.organization.subtitle',
    defaultMessage:
      'Shown on Device Owner devices (Android 7+; organization name requires Android 8.0+). Clear a field to stop managing it on devices.',
  },
  nameLabel: { id: 'configEditor.organization.name.label', defaultMessage: 'Organization name' },
  nameHelp: {
    id: 'configEditor.organization.name.help',
    defaultMessage: 'Shown in Android’s managed-device disclosure (up to 128 characters).',
  },
  nameInvalid: {
    id: 'configEditor.organization.name.invalid',
    defaultMessage: 'Organization name must be single-line text without control characters.',
  },
  nameTooLong: {
    id: 'configEditor.organization.name.tooLong',
    defaultMessage: 'Organization name must be 128 characters or fewer.',
  },
  lockScreenLabel: { id: 'configEditor.organization.lockScreenInfo.label', defaultMessage: 'Lock-screen text' },
  lockScreenHelp: {
    id: 'configEditor.organization.lockScreenInfo.help',
    defaultMessage:
      'Shown on the Android lock screen (up to 256 characters). When set, replaces one-off lock-screen messages on the next configuration sync.',
  },
  lockScreenInvalid: {
    id: 'configEditor.organization.lockScreenInfo.invalid',
    defaultMessage: 'Lock-screen text contains invalid control characters.',
  },
  lockScreenTooLong: {
    id: 'configEditor.organization.lockScreenInfo.tooLong',
    defaultMessage: 'Lock-screen text must be 256 characters or fewer.',
  },
  shortSupportLabel: {
    id: 'configEditor.organization.shortSupportMessage.label',
    defaultMessage: 'Short support message',
  },
  shortSupportHelp: {
    id: 'configEditor.organization.shortSupportMessage.help',
    defaultMessage: 'Shown when a user taps a setting blocked by your organization (up to 200 characters).',
  },
  shortSupportInvalid: {
    id: 'configEditor.organization.shortSupportMessage.invalid',
    defaultMessage: 'Short support message contains invalid control characters.',
  },
  shortSupportTooLong: {
    id: 'configEditor.organization.shortSupportMessage.tooLong',
    defaultMessage: 'Short support message must be 200 characters or fewer.',
  },
  longSupportLabel: {
    id: 'configEditor.organization.longSupportMessage.label',
    defaultMessage: 'Long support message',
  },
  longSupportHelp: {
    id: 'configEditor.organization.longSupportMessage.help',
    defaultMessage: 'Shown on Android’s Device Admin details screen (up to 1,000 characters).',
  },
  longSupportInvalid: {
    id: 'configEditor.organization.longSupportMessage.invalid',
    defaultMessage: 'Long support message contains invalid control characters.',
  },
  longSupportTooLong: {
    id: 'configEditor.organization.longSupportMessage.tooLong',
    defaultMessage: 'Long support message must be 1,000 characters or fewer.',
  },
  navInvalid: { id: 'configEditor.organization.navInvalid', defaultMessage: 'Check organization' },
  toastTitle: { id: 'configEditor.organization.invalidTitle', defaultMessage: 'Check organization text' },
  toastBody: {
    id: 'configEditor.organization.invalidBody',
    defaultMessage: 'Fix the highlighted organization or lock-screen fields before saving.',
  },
});
const kioskTitleMessages = defineMessages({
  label: { id: 'configEditor.kiosk.title.label', defaultMessage: 'Kiosk title' },
  modeLabel: { id: 'configEditor.kiosk.title.modeLabel', defaultMessage: 'Kiosk header mode' },
  modeDefault: { id: 'configEditor.kiosk.title.mode.default', defaultMessage: 'Default' },
  modeCustom: { id: 'configEditor.kiosk.title.mode.custom', defaultMessage: 'Custom' },
  modeHidden: { id: 'configEditor.kiosk.title.mode.hidden', defaultMessage: 'Hidden' },
  help: {
    id: 'configEditor.kiosk.title.help',
    defaultMessage:
      'Header shown at the top of the kiosk launcher grid. Default shows “MDMesh Kiosk”; Hidden removes the header bar.',
  },
  placeholder: { id: 'configEditor.kiosk.title.placeholder', defaultMessage: 'Enter custom title (up to 80 characters)' },
  empty: {
    id: 'configEditor.kiosk.title.empty',
    defaultMessage: 'Enter a custom kiosk title, or choose Default or Hidden.',
  },
  invalid: {
    id: 'configEditor.kiosk.title.invalid',
    defaultMessage: 'Kiosk title must be single-line text without control characters.',
  },
  tooLong: {
    id: 'configEditor.kiosk.title.tooLong',
    defaultMessage: 'Kiosk title must be 80 characters or fewer.',
  },
  navInvalid: { id: 'configEditor.kiosk.title.navInvalid', defaultMessage: 'Check title' },
  toastTitle: { id: 'configEditor.kiosk.title.invalidTitle', defaultMessage: 'Check the kiosk title' },
});

const qrUnchecked = defineMessage<{ keys: string }>({
  id: 'configEditor.enrollment.qrUnchecked',
  defaultMessage:
    "{keys}: added to the code as typed. MDMesh doesn't know these entries, so it can't check them: a wrong name or value can stop the device's setup.",
});
const usbDebuggingKioskWarn = defineMessage({
  id: 'configEditor.restrictions.usbDebugging.kioskOnWarning',
  defaultMessage:
    'On with kiosk mode: a computer this device trusted before kiosk started can leave the kiosk. In lock task, new computers can only be trusted during setup or after a PIN exit.',
});
const networkGroupMessages = defineMessages({
  cellular: { id: 'configEditor.network.group.cellular', defaultMessage: 'Cellular and calling' },
  locationAndConnectivity: {
    id: 'configEditor.network.group.locationAndConnectivity',
    defaultMessage: 'Location and connectivity',
  },
});
const bandMessages = defineMessages({
  identitySubtitle: {
    id: 'configEditor.identity.subtitle',
    defaultMessage: 'Console metadata separated from branding shown on enrolled devices.',
  },
  consoleIdentity: { id: 'configEditor.identity.consoleBand', defaultMessage: 'Console identity' },
  consoleIdentityDesc: { id: 'configEditor.identity.consoleBandDesc', defaultMessage: 'Only admins see this' },
  deviceBranding: { id: 'configEditor.identity.brandingBand', defaultMessage: 'Device branding & lock screen' },
  networkWireless: { id: 'configEditor.network.group.wireless', defaultMessage: 'Wi-Fi and Bluetooth' },
  securityHardware: { id: 'configEditor.security.group.hardware', defaultMessage: 'Hardware and USB' },
  securityApps: { id: 'configEditor.security.group.apps', defaultMessage: 'App installs and accounts' },
  securityLocks: { id: 'configEditor.security.group.locks', defaultMessage: 'Device locks' },
  kioskButtons: { id: 'configEditor.kiosk.group.buttons', defaultMessage: 'Buttons and system screens' },
  kioskLeaving: { id: 'configEditor.kiosk.group.leaving', defaultMessage: 'Leaving kiosk mode' },
  kioskLook: { id: 'configEditor.kiosk.group.look', defaultMessage: 'Launcher look' },
  subConsole: { id: 'configEditor.nav.sub.console', defaultMessage: 'Console identity' },
  subBranding: { id: 'configEditor.nav.sub.branding', defaultMessage: 'Device branding' },
  subKioskButtons: { id: 'configEditor.nav.sub.kioskButtons', defaultMessage: 'Buttons & screens' },
  subKioskLeaving: { id: 'configEditor.nav.sub.kioskLeaving', defaultMessage: 'Leaving kiosk' },
  subKioskLook: { id: 'configEditor.nav.sub.kioskLook', defaultMessage: 'Launcher look' },
  subNetworkWireless: { id: 'configEditor.nav.sub.networkWireless', defaultMessage: 'Wi-Fi & Bluetooth' },
  subNetworkCellular: { id: 'configEditor.nav.sub.networkCellular', defaultMessage: 'Cellular & calling' },
  subNetworkLocation: { id: 'configEditor.nav.sub.networkLocation', defaultMessage: 'Location & sync' },
  subNetworkDns: { id: 'configEditor.nav.sub.networkDns', defaultMessage: 'Private DNS' },
  subSecurityHardware: { id: 'configEditor.nav.sub.securityHardware', defaultMessage: 'Hardware & USB' },
  subSecurityApps: { id: 'configEditor.nav.sub.securityApps', defaultMessage: 'App installs' },
  subSecurityLocks: { id: 'configEditor.nav.sub.securityLocks', defaultMessage: 'Device locks' },
  subSecurityPasscode: { id: 'configEditor.nav.sub.securityPasscode', defaultMessage: 'Passcode & lock' },
  subSecurityDateTime: { id: 'configEditor.nav.sub.securityDateTime', defaultMessage: 'Date & time' },
  subSecurityDisplay: { id: 'configEditor.nav.sub.securityDisplay', defaultMessage: 'Display' },
});
const bandCountMessages = {
  fieldsSet: defineMessage<{ count: number }>({
    id: 'configEditor.band.fieldsSet',
    defaultMessage: '{count, plural, =0 {Not set} one {# field set} other {# fields set}}',
  }),
  enforcedCount: defineMessage<{ count: number }>({
    id: 'configEditor.band.enforcedCount',
    defaultMessage: '{count} enforced',
  }),
  rulesActive: defineMessage<{ count: number }>({
    id: 'configEditor.band.rulesActive',
    defaultMessage: '{count, plural, one {# rule active} other {# rules active}}',
  }),
};
const legacyCardMessages = defineMessages({
  subtitle: {
    id: 'configEditor.legacy.subtitle',
    defaultMessage:
      'Only the legacy launcher reads these, and only with LEGACY_DEVICE_API=1, on a configuration no MDMesh agent uses or enrolls into.',
  },
  appsRemoveNote: {
    id: 'configEditor.apps.onDevicesNote',
    defaultMessage:
      '“Do not install” keeps an app listed without installing it. “Remove” takes the app out of this configuration. Only the legacy launcher uninstalls it.',
  },
  appsRemoveNoteKiosk: {
    id: 'configEditor.apps.onDevicesNoteKiosk',
    defaultMessage:
      '“Do not install” keeps an app listed without installing it. “Remove” takes the app out of this configuration. Only the legacy launcher uninstalls it. “Show in kiosk” sets whether an installed app appears in the kiosk launcher.',
  },
});

/** Configuration editor; `:id` is a configuration id or "new" (optionally `?from=<id>`). */
export function ConfigEditorPage() {
  const { id = '' } = useParams();
  const [params] = useSearchParams();
  // A new configuration, blank or from a template, needs add_config (ext/core/access.ts), as its save does. Without
  // it, /new says so, as a page the role cannot use does, instead of an editor whose save the server refuses.
  const canAdd = usePermission(CORE_ACTION_ACCESS.addConfig);
  if (id === 'new' && !canAdd) return <NoAccess />;
  const from = id === 'new' ? params.get('from') : null;
  // A new key per target: /new → /new?from=2 keeps the pathname, so the editor must remount by hand.
  return <EditorLoader key={`${id}|${from ?? ''}`} id={id} from={from} />;
}

type Loaded =
  | { kind: 'loading' }
  | { kind: 'error'; reason: string }
  | { kind: 'missing'; template: boolean }
  | { kind: 'ready'; initial: Configuration; base: Configuration | null };

/** The app library for the picker and the main-app choices: loading, failed (with Retry), or the apps. */
type Library = Application[] | 'loading' | 'error';

/** A configuration id from the URL: digits only (Number() would also take "1e1", "0x2" or " 2"). */
const parseId = (s: string | null): number | null => (s != null && /^\d{1,9}$/.test(s) ? Number(s) : null);
const NEW_TITLE = 'New configuration';

function EditorLoader({ id, from }: { id: string; from: string | null }) {
  const isNew = id === 'new';
  const [state, setState] = useState<Loaded>({ kind: 'loading' });
  const [library, setLibrary] = useState<Library>('loading');
  const [libraryAttempt, setLibraryAttempt] = useState(0);
  const [sync, setSync] = useState<ConfigSyncSummary[] | null>(null);
  const [syncFailed, setSyncFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    getSyncSummary().then(setSync, () => setSyncFailed(true));
  }, []);

  useEffect(() => {
    let cancelled = false;
    setLibrary('loading');
    listApplications()
      .then((a) => !cancelled && setLibrary(a.filter((x) => (x.type ?? 'app') !== 'web')))
      .catch(() => !cancelled && setLibrary('error'));
    return () => {
      cancelled = true;
    };
  }, [libraryAttempt]);

  useEffect(() => {
    let cancelled = false;
    const wanted = isNew ? from : id;
    if (isNew && !wanted) {
      setState({ kind: 'ready', initial: cloneForNew(null), base: null });
      return;
    }
    const num = parseId(wanted);
    if (num == null) {
      setState({ kind: 'missing', template: isNew });
      return;
    }
    setState({ kind: 'loading' });
    // The full configuration (GET /configurations/{id}): the list endpoint's rows lack `files`,
    // `applicationSettings` and `applicationUsageParameters`, and a save (PUT) replaces those lists with whatever it
    // carries, so editing from a list row would delete them. The assigned apps load separately (Editor).
    getConfiguration(num)
      .then((c) => {
        if (cancelled) return;
        if (!c || c.id !== num) setState({ kind: 'missing', template: isNew });
        else setState({ kind: 'ready', initial: isNew ? cloneForNew(c) : c, base: isNew ? c : null });
      })
      .catch((e) => {
        if (cancelled) return;
        // The server answers an id that does not exist, or one this user may not open, with "permission denied".
        const denied = e instanceof ApiError && e.message === 'error.permission.denied';
        setState(denied ? { kind: 'missing', template: isNew } : { kind: 'error', reason: apiErrorText(e) });
      });
    return () => {
      cancelled = true;
    };
  }, [id, from, isNew, attempt]);

  const crumbs = (label: string) => (
    <Breadcrumb items={[{ label: 'Configurations', to: paths.configurations }, { label }]} />
  );

  if (state.kind !== 'ready') {
    // The name comes with the configuration: until then a placeholder, and after a failure just "Configuration" (an id
    // from the URL reads like a name it doesn't have).
    const title = isNew ? NEW_TITLE : 'Configuration';
    return (
      <>
        <PageHeader
          title={
            state.kind === 'loading' && !isNew ? (
              <>
                {/* The placeholder is hidden from assistive technology: the heading keeps a name meanwhile. */}
                <span className="v2-visually-hidden">{title}</span>
                <Skeleton width="10em" height="title" />
              </>
            ) : (
              title
            )
          }
          docTitle={title}
          breadcrumb={crumbs(title)}
        />
        {state.kind === 'loading' ? (
          <Card aria-busy="true">
            <SkeletonFacts count={6} label="Loading configuration" />
          </Card>
        ) : state.kind === 'error' ? (
          <ErrorState thing="this configuration" detail={state.reason || undefined} onRetry={() => setAttempt((n) => n + 1)} />
        ) : (
          <Card>
            <EmptyState
              icon={<IconConfigurations />}
              title={state.template ? 'Template not found' : 'Configuration not found'}
              action={
                <ButtonLink to={paths.configurations}>
                  All configurations
                </ButtonLink>
              }
            >
              {state.template
                ? 'The configuration to copy no longer exists, or you don’t have access to it.'
                : 'It may have been deleted, or you don’t have access to it.'}
            </EmptyState>
          </Card>
        )}
      </>
    );
  }

  const configId = isNew ? null : (state.initial.id ?? null);
  const syncRow = configId != null ? sync?.find((r) => r.configurationId === configId) : undefined;
  return (
    <Editor
      initial={state.initial}
      base={state.base}
      library={library}
      onRetryLibrary={() => setLibraryAttempt((n) => n + 1)}
      syncRow={syncRow}
      syncKnown={sync != null && !syncFailed}
      crumbs={crumbs}
    />
  );
}

// ---- section layout ----------------------------------------------------------------------------------------------

type SectionId = 'identity' | 'apps' | 'updates' | 'kiosk' | 'network' | 'security' | 'enrollment' | 'headwind';

const FIELD: Record<string, FieldDef> = Object.fromEntries(CONFIG_FIELDS.map((f) => [f.key, f]));
const LEGACY_KEYS: ReadonlySet<string> = new Set(LEGACY_FIELDS.map((f) => f.key));

/** Which nav section a field's change counts towards. */
function sectionOf(f: FieldDef): SectionId {
  if (LEGACY_KEYS.has(f.key)) return 'headwind';
  switch (f.group) {
    case 'Identity':
      return 'identity';
    case 'Apps':
      return 'apps';
    case 'Kiosk':
    case 'Kiosk appearance':
      return 'kiosk';
    case 'Network':
      return 'network';
    case 'Restrictions':
    case 'Security':
      return 'security';
    case 'Enrollment':
      return 'enrollment';
    default:
      return 'headwind';
  }
}

type Item = { id?: string; eyebrow: string } | { id?: string; eyebrowMessage: MessageDescriptor } | string;

const NETWORK_WIRELESS_KEYS = ['wifi', 'wifiRadio', 'bluetooth', 'bluetoothSharing'] as const;
const NETWORK_CELLULAR_KEYS = [
  'mobileNetworks',
  'dataRoaming',
  'airplaneMode',
  'tethering',
  'outgoingCalls',
  'sms',
  'networkReset',
] as const;
const NETWORK_LOCATION_KEYS = ['locationServices', 'requestUpdates', 'connectivityMode'] as const;

const SECURITY_HARDWARE_KEYS = ['camera', 'usbStorage', 'usbDataSignaling', 'usbDebugging'] as const;
const SECURITY_APPS_KEYS = ['installUnknownSources', 'uninstallApps', 'modifyAccounts'] as const;
const SECURITY_LOCKS_KEYS = ['keyguard', 'disableScreenshots', 'disableFactoryReset', 'disableSafeBoot'] as const;

/** Field order and sub-groups; every primary field not listed falls through to the end of its section. */
const LAYOUT: Record<'kiosk' | 'network' | 'security' | 'enrollment', Item[]> = {
  kiosk: [
    'kioskMode',
    { id: 'kiosk-buttons', eyebrowMessage: bandMessages.kioskButtons },
    'kioskHome',
    'kioskRecents',
    'kioskNotifications',
    'kioskSystemInfo',
    'kioskKeyguard',
    'kioskLockButtons',
    'kioskLockVolume',
    { id: 'kiosk-exit', eyebrowMessage: bandMessages.kioskLeaving },
    'kioskExit',
    'password',
    { id: 'kiosk-look', eyebrowMessage: bandMessages.kioskLook },
    'kioskTitle',
    'backgroundColor',
    'textColor',
    'iconSize',
  ],
  network: [
    ...NETWORK_WIRELESS_KEYS,
    { id: 'network-cellular', eyebrowMessage: networkGroupMessages.cellular },
    ...NETWORK_CELLULAR_KEYS,
    { id: 'network-location', eyebrowMessage: networkGroupMessages.locationAndConnectivity },
    ...NETWORK_LOCATION_KEYS,
  ],
  security: [
    ...SECURITY_HARDWARE_KEYS,
    ...SECURITY_APPS_KEYS,
    ...SECURITY_LOCKS_KEYS,
  ],
  enrollment: ['wifiSSID', 'wifiPassword', 'wifiSecurityType', 'qrParameters'],
};
// `dateTime` is rendered inside SystemSettingsControls under the "Date and time" sub-group of Security;
// `backgroundImageUrl` is rendered right after the kiosk background image control in Kiosk appearance.
const CUSTOM_PLACED_FIELDS: ReadonlySet<string> = new Set(['dateTime', 'backgroundImageUrl']);
for (const [sec, items] of Object.entries(LAYOUT) as Array<[keyof typeof LAYOUT, Item[]]>) {
  const placed = new Set(items.filter((i): i is string => typeof i === 'string'));
  for (const f of PRIMARY_FIELDS) if (sectionOf(f) === sec && !placed.has(f.key) && !CUSTOM_PLACED_FIELDS.has(f.key)) items.push(f.key);
}
const NETWORK_KNOWN: ReadonlySet<string> = new Set([
  ...NETWORK_WIRELESS_KEYS,
  ...NETWORK_CELLULAR_KEYS,
  ...NETWORK_LOCATION_KEYS,
]);
const NETWORK_EXTRA_KEYS = LAYOUT.network.filter((i): i is string => typeof i === 'string' && !NETWORK_KNOWN.has(i));
const SECURITY_KNOWN: ReadonlySet<string> = new Set([
  ...SECURITY_HARDWARE_KEYS,
  ...SECURITY_APPS_KEYS,
  ...SECURITY_LOCKS_KEYS,
]);
const SECURITY_EXTRA_KEYS = LAYOUT.security.filter((i): i is string => typeof i === 'string' && !SECURITY_KNOWN.has(i));

/** Counts how many tri-state fields in `keys` currently have a managed value (not null/undefined). */
function countManagedFields(draft: Configuration, keys: readonly string[]): number {
  let n = 0;
  for (const k of keys) {
    const def = FIELD[k];
    if (def && readConfigField(draft, def) != null) n++;
  }
  return n;
}

/** Kiosk rows whose control is wide (long or three choices, a field with a button): it goes under the label, as the
 *  background image's does. Switches and Allow/Block stay on the right. */
const UNDER_LABEL = new Set([
  'kioskExit', 'password', 'kioskTitle', 'backgroundColor', 'textColor', 'iconSize', 'backgroundImageUrl',
]);

/** Board help where it is clearer and still accurate; otherwise configFields help is used. */
const HELP: Record<string, string> = {
  kioskMode: 'When off, the settings below are ignored and the device uses its own launcher.',
  kioskHome: 'The Android home button or gesture.',
  kioskRecents: 'The app switcher. Needs Home button on (Android requires it).',
  kioskNotifications: 'The notification shade. Needs Home button on (Android requires it).',
};

const SECTION_SUB = {
  kiosk: 'Lock the screen to the apps marked “Show in kiosk”.',
  network: `Radios, location and connectivity. ${GROUP_NOTES.Network ?? ''}`.trim(),
  security: `What people on the device can change. ${GROUP_NOTES.Restrictions ?? ''}`.trim(),
  enrollment: GROUP_NOTES.Enrollment ?? '',
};

const LEGACY_NOTE = 'The MDMesh agent ignores these. They stay stored, and saving keeps their values.';

// ---- change detection ----------------------------------------------------------------------------------------------

const norm = (v: unknown) => (v === undefined ? null : v);
/** Switch fields map to Java primitive booleans (default false), so absent/null and false are equal. */
const normField = (f: FieldDef, v: unknown) => (f.type === 'switch' ? v === true : norm(v));

function appsSignature(c: Configuration): string {
  return ((c.applications ?? []) as ConfigApp[])
    .map((a) => `${a.id}:${a.action ?? 1}:${a.showIcon === false ? 0 : 1}:${a.usedVersionId ?? ''}`)
    .sort()
    .join(',');
}

/** Order-free: setting a permission back to what it was is no change, wherever the rule moved in the list. */
function appPermissionsSignature(c: Configuration): string {
  const rules = Array.isArray(c.managedAppPermissions) ? (c.managedAppPermissions as Array<Record<string, unknown>>) : [];
  return rules
    .map((r) => `${String(r?.applicationId)} ${String(r?.permission)} ${String(r?.state)}`)
    .sort()
    .join(',');
}

function sameFieldValue(f: FieldDef, a: unknown, b: unknown): boolean {
  return deepEqual(normField(f, a), normField(f, b));
}

function changedKeys(before: Configuration, after: Configuration): Set<string> {
  const out = new Set<string>();
  for (const f of CONFIG_FIELDS) {
    if (!sameFieldValue(f, readConfigField(before, f), readConfigField(after, f))) out.add(f.key);
  }
  // The background image picker is a managed asset control rather than a generic CONFIG_FIELDS control.
  // Its identity must still participate in the editor's dirty state and save/apply flow without double-counting
  // alongside backgroundImageUrl for a single replace/remove or legacy-URL edit.
  const bgAction = norm(after.backgroundImageAction);
  const bgPlacementChanged = norm(before.backgroundImageFit) !== norm(after.backgroundImageFit)
    || norm(before.backgroundImageFocalX) !== norm(after.backgroundImageFocalX)
    || norm(before.backgroundImageFocalY) !== norm(after.backgroundImageFocalY);
  const bgUrlChanged = norm(before.backgroundImageUrl) !== norm(after.backgroundImageUrl);
  if (bgAction === 'replace' || bgAction === 'remove') {
    out.delete('backgroundImageUrl');
    out.add('backgroundImageFileId');
  } else if (bgPlacementChanged || (norm(before.backgroundImageFileId) !== norm(after.backgroundImageFileId) && !bgUrlChanged)) {
    out.add('backgroundImageFileId');
  }
  if (appsSignature(before) !== appsSignature(after)) out.add('applications');
  if (appPermissionsSignature(before) !== appPermissionsSignature(after)) out.add('managedAppPermissions');
  if (systemUpdateChanged(before, after)) out.add('systemUpdate');
  if (organizationPolicyChanged(before, after)) out.add('organization');
  if (kioskTitleChanged(before, after)) out.add('kioskTitle');
  if (passwordPolicyChanged(before, after)) out.add('passwordPolicy');
  if (privateDnsChanged(before, after)) out.add('privateDns');
  if (systemSettingsChanged(before, after)) out.add('system');
  return out;
}

const changedLabel = (n: number) => (n > 0 ? `${n} changed` : '');

/** Save-bar sentence for a configuration devices use: agents too old for config.apply never pick a change up. */
function syncMessage(row: ConfigSyncSummary, intl: IntlShape): string {
  const old = Math.min(row.unsupported, row.total);
  if (old === 0) return intl.formatMessage(configReachMessages.editorReach);
  const tooOld = (n: number) => `${n === 1 ? 'has an agent' : 'have agents'} too old for configuration sync`;
  if (old === row.total)
    return `${row.total === 1 ? 'The device' : `All ${row.total} devices`} using this configuration ${tooOld(row.total)}, so ${row.total === 1 ? 'it does' : 'they do'} not pick up changes until the agent is updated.`;
  return intl.formatMessage(configReachMessages.editorReachExcept, { count: old });
}

// ---- editor ------------------------------------------------------------------------------------------------------

function Editor({
  initial,
  base,
  library,
  onRetryLibrary,
  syncRow,
  syncKnown,
  crumbs,
}: {
  initial: Configuration;
  /** The template a new configuration copies (`?from=`). */
  base: Configuration | null;
  library: Library;
  onRetryLibrary: () => void;
  syncRow: ConfigSyncSummary | undefined;
  syncKnown: boolean;
  crumbs: (label: string) => ReactNode;
}) {
  const toast = useToast();
  const saving = useAttempt(`config-save:${initial.id ?? 'new'}`);
  const intl = useIntl();
  const apps = useMemo(() => (Array.isArray(library) ? library : []), [library]);
  const libraryReady = Array.isArray(library);
  const isNew = initial.id == null;
  const readOnly = !isNew && isLocked(initial);
  const [draft, setDraft] = useState<Configuration>(() => ({ ...initial }));
  // The unmodified starting point for change detection. Kept separate from `initial` because the configuration
  // endpoint omits `applications`: once the real assigned apps load, both draft and baseline get them.
  const [baseline, setBaseline] = useState<Configuration>(() => ({ ...initial }));
  const [busy, setBusy] = useState(false);
  const [pickerOpen, setPickerOpen] = useState(false);
  const [confirmKeys, setConfirmKeys] = useState<string[] | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [copying, setCopying] = useState(false);
  // Duplicate (PUT /configurations/copy) and Delete both need copy_config (ext/core/access.ts).
  const canCopy = usePermission(CORE_ACTION_ACCESS.copyConfig);
  // What the server checks for a save (ConfigurationResource PUT): configurations, and add_config for a new one.
  const mayEdit = usePermission(CORE_PAGE_ACCESS.configurations);
  const mayAdd = usePermission(CORE_ACTION_ACCESS.addConfig);
  const canSave = mayEdit && (!isNew || mayAdd);
  const [nameError, setNameError] = useState<string | null>(null);
  const [advanced, setAdvanced] = useState(false);
  // Discards so far: the apps table files its rows again by their restored state.
  const [discards, setDiscards] = useState(0);
  const nameRef = useRef<HTMLInputElement>(null);
  const kioskTitleInputRef = useRef<HTMLInputElement>(null);
  const [kioskTitleMode, setKioskTitleMode] = useState<KioskTitleMode>(() => readKioskTitleMode(initial));
  const [customKioskTitle, setCustomKioskTitle] = useState<string>(() =>
    readKioskTitleMode(initial) === 'custom' ? (readKioskTitle(initial) ?? '') : '',
  );
  const [backgroundUploading, setBackgroundUploading] = useState(false);
  const [galleryOpen, setGalleryOpen] = useState(false);
  const mayDeleteFiles = usePermission(CORE_ACTION_ACCESS.uploadFile);
  const ids = useId();

  // The assigned apps: the configuration's own, or the template's for a copy. Until they arrive, saving is blocked
  // (a PUT replaces the whole app set and, with desired state, the kiosk allowlist on every device). A failed fetch
  // does not unblock it (fail closed); Retry instead.
  const appsSource = isNew ? (base?.id ?? null) : (initial.id ?? null);
  const [appsReady, setAppsReady] = useState(appsSource == null);
  const [appsError, setAppsError] = useState(false);
  const [appsAttempt, setAppsAttempt] = useState(0);
  useEffect(() => {
    if (appsSource == null) return;
    let cancelled = false;
    setAppsError(false);
    getConfigurationApps(appsSource)
      .then((assigned) => {
        if (cancelled) return;
        setDraft((d) => ({ ...d, applications: assigned.map((a) => ({ ...a })) }));
        setBaseline((b) => ({ ...b, applications: assigned.map((a) => ({ ...a })) }));
        setAppsReady(true);
      })
      .catch(() => {
        if (!cancelled) setAppsError(true);
      });
    return () => {
      cancelled = true;
    };
  }, [appsSource, appsAttempt]);

  const set = useCallback((key: string, value: unknown) => setDraft((d) => {
    if (key === 'locationServices') {
      return { ...d, locationServices: value, locationServicesAction: locationServicesAction(value) };
    }
    if (key === 'backgroundImageUrl') {
      const trimmed = typeof value === 'string' ? value.trim() : '';
      if (trimmed === '') {
        if (baseline.backgroundImageFileId != null) {
          return {
            ...d,
            backgroundImageUrl: undefined,
            backgroundImageFileId: null,
            backgroundImageSha256: null,
            backgroundImageAction: 'remove',
          };
        }
        return {
          ...d,
          backgroundImageUrl:
            baseline.backgroundImageUrl == null || baseline.backgroundImageUrl === ''
              ? baseline.backgroundImageUrl
              : '',
          backgroundImageFileId: null,
          backgroundImageSha256: null,
          backgroundImageAction: undefined,
        };
      }
      if (
        baseline.backgroundImageFileId != null
        && trimmed === String(baseline.backgroundImageUrl ?? '').trim()
      ) {
        return {
          ...d,
          backgroundImageUrl: value,
          backgroundImageFileId: baseline.backgroundImageFileId,
          backgroundImageSha256: baseline.backgroundImageSha256,
          backgroundImageAction: undefined,
        };
      }
      return {
        ...d,
        backgroundImageUrl: value,
        backgroundImageFileId: null,
        backgroundImageSha256: null,
        backgroundImageAction: undefined,
      };
    }
    const def = FIELD[key];
    return def ? writeConfigField(d, def, value) : { ...d, [key]: value };
  }), [baseline]);

  const changed = useMemo(() => {
    const keys = changedKeys(baseline, draft);
    if (kioskTitleMode !== readKioskTitleMode(baseline)) keys.add('kioskTitle');
    return keys;
  }, [baseline, draft, kioskTitleMode]);

  const kioskOn = draft.kioskMode === true;
  const allowed: ConfigApp[] = draft.applications ?? [];
  const allowedIds = useMemo(() => new Set(allowed.map((a) => a.id)), [allowed]);
  // Only an installed app that is shown in kiosk can be the main app.
  const mainAppChoices = apps.filter((a) =>
    allowed.some((x) => x.id === a.id && (x.action ?? 1) === 1 && x.showIcon !== false),
  );

  // The server marks a well-known default PIN; once the PIN is edited here that flag is stale.
  const defaultPin = hasDefaultPin(draft) && (draft.password ?? '') === (baseline.password ?? '');
  const noPin = hasNoPin(draft);
  // A new or changed PIN must follow the rule; one saved before it may stay as it is (a copy is new: it may not).
  const qrEdited = norm(draft.qrParameters) !== norm(baseline.qrParameters);
  const pinProblem = readOnly ? null : exitPinProblem(draft.password, isNew ? null : baseline.password);
  const legacyPin = !pinProblem && hasLegacyPin(draft);
  // Kiosk mode off folds the kiosk rows into one line; Show them opens them, disabled, until kiosk mode is turned on.
  const [kioskShown, setKioskShown] = useState(false);
  if (kioskOn && kioskShown) setKioskShown(false);
  const kioskOpen = kioskOn || kioskShown;
  const jumpSeqRef = useRef(0);
  const [pendingJump, setPendingJump] = useState<{ target: FieldReplacement; seq: number } | null>(null);
  const jumpToReplacement = useCallback((replaced: FieldReplacement) => {
    const labelEl = document.getElementById(`${ids}-${replaced.target}`);
    const rowEl = labelEl?.closest<HTMLElement>('.v2-fieldrow, .v2-tri-row') ?? null;
    const sectionEl = document.getElementById(replaced.section);
    const container = rowEl ?? sectionEl;
    if (!container) return;

    let focusTarget: HTMLElement | null = null;
    if (rowEl) {
      const labelled = rowEl.querySelector<HTMLElement>(`[aria-labelledby="${ids}-${replaced.target}"]`);
      if (labelled && labelled.matches(FOCUSABLE) && !labelled.matches(':disabled') && !labelled.closest('[inert]')) {
        focusTarget = labelled;
      } else {
        const insideControl = rowEl.querySelector('.v2-fieldrow__control, .v2-tri-row__ctl');
        const candidates = Array.from(insideControl?.querySelectorAll<HTMLElement>(FOCUSABLE) ?? []).filter(
          (el) => !el.matches(':disabled') && !el.closest('[inert]'),
        );
        focusTarget = candidates.find((el) => el.tabIndex >= 0) ?? candidates[0] ?? null;
      }
    }
    if (!focusTarget) {
      if (!container.hasAttribute('tabindex')) container.setAttribute('tabindex', '-1');
      focusTarget = container;
    }
    revealAndFocus(container, rowEl ? 'center' : 'start', focusTarget);
  }, [ids]);

  useEffect(() => {
    if (!pendingJump) return;
    if (pendingJump.target.section === 'kiosk' && !kioskOpen) return;
    const { target, seq } = pendingJump;
    const frame = requestAnimationFrame(() => {
      jumpToReplacement(target);
      setPendingJump((cur) => (cur?.seq === seq ? null : cur));
    });
    return () => cancelAnimationFrame(frame);
  }, [pendingJump, kioskOpen, jumpToReplacement]);
  // A PIN or kiosk title that stops the save stays out of the fold, editable, until kiosk mode is on.
  const [pinKept, setPinKept] = useState(false);
  const pinOut = !kioskOn && (pinKept || pinProblem != null);
  if (pinOut !== pinKept) setPinKept(pinOut);

  const deviceCount = isNew ? 0 : affectedDeviceCount(syncRow);
  const kioskKeys = isNew ? [] : kioskAffectingChanges(baseline, draft);

  // ---- sections and their changes ----
  const changedIn = (sec: SectionId) => {
    let n = 0;
    for (const k of changed) {
      if (k === 'applications') n += sec === 'apps' ? 1 : 0;
      else if (k === 'systemUpdate') n += sec === 'updates' ? 1 : 0;
      else if (k === 'organization') n += sec === 'identity' ? 1 : 0;
      else if (k === 'kioskTitle') n += sec === 'kiosk' ? 1 : 0;
      else if (k === 'passwordPolicy') n += sec === 'security' ? 1 : 0;
      else if (k === 'privateDns') n += sec === 'network' ? 1 : 0;
      else if (k === 'system') n += sec === 'security' ? 1 : 0;
      else if (k === 'backgroundImageFileId') n += sec === 'kiosk' ? 1 : 0;
      else if (FIELD[k] && sectionOf(FIELD[k]) === sec) n++;
    }
    return readOnly ? 0 : n;
  };
  const systemUpdateDraft = readSystemUpdatePolicy(draft);
  const systemUpdateValidation = useMemo(
    () => validateSystemUpdatePolicy(systemUpdateDraft),
    [systemUpdateDraft],
  );
  const systemUpdateInvalid = !readOnly && !systemUpdateValidation.valid;
  const systemSettingsDraft = readSystemSettingsPolicy(draft);
  const systemSettingsBaseline = readSystemSettingsPolicy(baseline);
  const systemSettingsValidation = useMemo(
    () => validateSystemSettingsPolicy(systemSettingsDraft),
    [systemSettingsDraft],
  );
  const systemSettingsInvalid = !readOnly && !systemSettingsValidation.valid;
  const organizationDraft = readOrganizationPolicy(draft);
  const organizationValidation = useMemo(
    () => validateOrganizationPolicy(organizationDraft),
    [organizationDraft],
  );
  const organizationInvalid = !readOnly && !organizationValidation.valid;
  const kioskTitleValidation = useMemo(
    () => validateKioskTitle(kioskTitleMode === 'custom' ? customKioskTitle : readKioskTitle(draft), kioskTitleMode),
    [kioskTitleMode, customKioskTitle, draft],
  );
  const kioskTitleInvalid = !readOnly && !kioskTitleValidation.valid;
  const [titleKept, setTitleKept] = useState(false);
  const titleOut = !kioskOn && (titleKept || kioskTitleInvalid);
  if (titleOut !== titleKept) setTitleKept(titleOut);
  const passwordPolicyDraft = readPasswordPolicy(draft);
  const passwordPolicyValidation = useMemo(
    () => validatePasswordPolicyInput(draft.policies?.passwordPolicy),
    [draft.policies?.passwordPolicy],
  );
  const passwordKeyguardConflict = !readOnly && hasPasswordKeyguardConflict(draft);
  const passwordPolicyInvalid = !readOnly && (!passwordPolicyValidation.valid || passwordKeyguardConflict);
  const privateDnsDraft = readPrivateDnsPolicy(draft);
  const privateDnsValidation = useMemo(
    () => validatePrivateDnsPolicy(draft.policies?.privateDns),
    [draft.policies?.privateDns],
  );
  const privateDnsInvalid = !readOnly && !privateDnsValidation.valid;
  const kioskChanged = changedIn('kiosk');
  const appsChanged = changedIn('apps');
  const hwChanged = changedIn('headwind');
  const identityChanged = changedIn('identity');
  const networkChanged = changedIn('network');
  const securityChanged = changedIn('security');

  // Live active/enforced counts for band headers and SectionNav rail badges.
  const orgSetCount = [
    organizationDraft?.name,
    organizationDraft?.lockScreenInfo,
    organizationDraft?.shortSupportMessage,
    organizationDraft?.longSupportMessage,
  ].filter((v) => typeof v === 'string' && v.trim() !== '').length;

  const wirelessEnforced = countManagedFields(draft, NETWORK_WIRELESS_KEYS);
  const cellularEnforced = countManagedFields(draft, NETWORK_CELLULAR_KEYS);
  const locationManaged = readConfigField(draft, FIELD.locationServices) != null ? 1 : 0;
  const privateDnsActive = privateDnsDraft != null ? 1 : 0;
  const networkTotalEnforced = wirelessEnforced + cellularEnforced + locationManaged + privateDnsActive;

  const hardwareEnforced = countManagedFields(draft, SECURITY_HARDWARE_KEYS);
  const appsLocksEnforced = countManagedFields(draft, SECURITY_APPS_KEYS);
  const deviceLocksEnforced = countManagedFields(draft, SECURITY_LOCKS_KEYS);
  const passcodeActive =
    (passwordPolicyDraft?.complexity !== undefined ? 1 : 0) +
    (passwordPolicyDraft?.maxTimeToLockSec !== undefined && !Number.isNaN(passwordPolicyDraft.maxTimeToLockSec) ? 1 : 0);
  const dateTimeManaged = readConfigField(draft, FIELD.dateTime) != null;
  const dateTimeActive =
    (dateTimeManaged ? 1 : 0) +
    (systemSettingsDraft?.autoTime !== undefined ? 1 : 0) +
    (systemSettingsDraft?.timeZone !== undefined ? 1 : 0);
  const displayActive =
    (systemSettingsDraft?.screenTimeout !== undefined ? 1 : 0) +
    (systemSettingsDraft?.keepScreenOn !== undefined ? 1 : 0) +
    (systemSettingsDraft?.autoBrightness !== undefined ? 1 : 0) +
    (systemSettingsDraft?.brightness !== undefined ? 1 : 0);
  const securityTotalEnforced =
    hardwareEnforced + appsLocksEnforced + deviceLocksEnforced + passcodeActive + dateTimeActive + displayActive;

  const coreMeta: Record<CoreConfigSection, ConfigSectionMeta> = {
    identity: {
      meta: organizationInvalid
        ? intl.formatMessage(organizationMessages.navInvalid)
        : identityChanged
          ? changedLabel(identityChanged)
          : orgSetCount > 0
            ? String(orgSetCount)
            : '',
      metaTone: organizationInvalid ? 'alert' : 'default',
      children: [
        { id: 'identity-console', label: intl.formatMessage(bandMessages.subConsole) },
        {
          id: 'identity-branding',
          label: intl.formatMessage(bandMessages.subBranding),
          meta: orgSetCount > 0 ? String(orgSetCount) : undefined,
        },
      ],
    },
    apps: { meta: appsChanged ? changedLabel(appsChanged) : String(allowed.length) },
    updates: {
      meta: systemUpdateInvalid
        ? intl.formatMessage(updatesInvalid.navMeta)
        : changedLabel(changedIn('updates')),
      metaTone: systemUpdateInvalid ? 'alert' : 'default',
    },
    kiosk: {
      meta: pinProblem
        ? 'Check PIN'
        : kioskTitleInvalid
          ? intl.formatMessage(kioskTitleMessages.navInvalid)
          : kioskChanged
            ? changedLabel(kioskChanged)
            : defaultPin
              ? 'Default PIN'
              : noPin
                ? 'No PIN'
                : legacyPin
                  ? 'Old PIN'
                  : '',
      metaTone:
        pinProblem || kioskTitleInvalid
          ? 'alert'
          : !kioskChanged && (defaultPin || noPin || legacyPin)
            ? 'warn'
            : 'default',
      children: kioskOpen
        ? [
            { id: 'kiosk-buttons', label: intl.formatMessage(bandMessages.subKioskButtons) },
            { id: 'kiosk-exit', label: intl.formatMessage(bandMessages.subKioskLeaving) },
            { id: 'kiosk-look', label: intl.formatMessage(bandMessages.subKioskLook) },
          ]
        : undefined,
    },
    network: {
      meta: privateDnsInvalid
        ? intl.formatMessage(privateDnsInvalidMsg.navMeta)
        : networkChanged
          ? changedLabel(networkChanged)
          : networkTotalEnforced > 0
            ? String(networkTotalEnforced)
            : '',
      metaTone: privateDnsInvalid ? 'alert' : 'default',
      children: [
        {
          id: 'network-wireless',
          label: intl.formatMessage(bandMessages.subNetworkWireless),
          meta: wirelessEnforced > 0 ? String(wirelessEnforced) : undefined,
        },
        {
          id: 'network-cellular',
          label: intl.formatMessage(bandMessages.subNetworkCellular),
          meta: cellularEnforced > 0 ? String(cellularEnforced) : undefined,
        },
        {
          id: 'network-location',
          label: intl.formatMessage(bandMessages.subNetworkLocation),
          meta: locationManaged > 0 ? String(locationManaged) : undefined,
        },
        {
          id: 'network-dns',
          label: intl.formatMessage(bandMessages.subNetworkDns),
          meta: privateDnsActive > 0 ? String(privateDnsActive) : undefined,
        },
      ],
    },
    security: {
      meta: passwordPolicyInvalid
        ? intl.formatMessage(passwordPolicyInvalidMsg.navMeta)
        : systemSettingsInvalid
          ? intl.formatMessage(systemInvalid.navMeta)
          : securityChanged
            ? changedLabel(securityChanged)
            : securityTotalEnforced > 0
              ? String(securityTotalEnforced)
              : '',
      metaTone: passwordPolicyInvalid || systemSettingsInvalid ? 'alert' : 'default',
      children: [
        {
          id: 'security-hardware',
          label: intl.formatMessage(bandMessages.subSecurityHardware),
          meta: hardwareEnforced > 0 ? String(hardwareEnforced) : undefined,
        },
        {
          id: 'security-apps',
          label: intl.formatMessage(bandMessages.subSecurityApps),
          meta: appsLocksEnforced > 0 ? String(appsLocksEnforced) : undefined,
        },
        {
          id: 'security-locks',
          label: intl.formatMessage(bandMessages.subSecurityLocks),
          meta: deviceLocksEnforced > 0 ? String(deviceLocksEnforced) : undefined,
        },
        {
          id: 'security-passcode',
          label: intl.formatMessage(bandMessages.subSecurityPasscode),
          meta: passcodeActive > 0 ? String(passcodeActive) : undefined,
        },
        {
          id: 'security-datetime',
          label: intl.formatMessage(bandMessages.subSecurityDateTime),
          meta: dateTimeActive > 0 ? String(dateTimeActive) : undefined,
        },
        {
          id: 'security-display',
          label: intl.formatMessage(bandMessages.subSecurityDisplay),
          meta: displayActive > 0 ? String(displayActive) : undefined,
        },
      ],
    },
    enrollment: { meta: changedLabel(changedIn('enrollment')) },
    headwind: { meta: hwChanged ? changedLabel(hwChanged) : String(LEGACY_FIELDS.length) },
  };
  // Extension sections: their namespaces of `extensions`, read only when the template is or the role may not save.
  const host = useConfigSections({ draft, baseline, setDraft, readOnly: readOnly || !canSave, coreMeta, idBase: ids });
  const count = readOnly ? 0 : changed.size + host.count;
  const guard = useLeaveGuard(count > 0, count);

  function addApps(chosen: Application[]) {
    const entries: ConfigApp[] = chosen.map((app) => ({
      id: app.id,
      name: app.name,
      pkg: app.pkg,
      version: app.version,
      // Same version the server would default to; lets the main-app picker resolve it.
      usedVersionId: app.latestVersion,
      action: 1,
      showIcon: true,
      remove: false,
    }));
    set('applications', [...allowed, ...entries]);
  }
  /** Change the assigned apps; a main app that is no longer installed and shown in kiosk is cleared. */
  function updateApps(id: number, next: (assigned: ConfigApp[]) => ConfigApp[]) {
    setDraft((d) => {
      const assigned = d.applications ?? [];
      const target = assigned.find((a) => a.id === id);
      const applications = next(assigned);
      // Permission rules are valid only for applications this configuration installs. Drop them at the same time as
      // the application assignment/action changes, rather than leaving an invisible rule for the server to reject.
      const installed = new Set(applications.filter((app) => (app.action ?? 1) === 1).map((app) => app.id));
      const managedAppPermissions = Array.isArray(d.managedAppPermissions)
        ? d.managedAppPermissions.filter((rule) => !!rule && typeof rule === 'object' && installed.has(Number((rule as Record<string, unknown>).applicationId)))
        : d.managedAppPermissions;
      const after = applications.find((a) => a.id === id);
      const stillMain = after != null && (after.action ?? 1) === 1 && after.showIcon !== false;
      const mainAppId = !stillMain && target?.usedVersionId != null && target.usedVersionId === d.mainAppId ? null : d.mainAppId;
      return { ...d, applications, managedAppPermissions, mainAppId };
    });
  }
  const removeApp = (id: number) => updateApps(id, (list) => list.filter((a) => a.id !== id));
  const setAppAction = (id: number, action: number) =>
    updateApps(id, (list) => list.map((a) => (a.id === id ? { ...a, action } : a)));
  // A hidden app cannot remain the kiosk's pinned main app: updateApps clears the stale selection.
  const setAppKioskVisibility = (id: number, showIcon: boolean) =>
    updateApps(id, (list) => list.map((a) => (a.id === id ? { ...a, showIcon } : a)));
  const setAppPermission = (applicationId: number, permission: string, state: string) => setDraft((d) => {
    const rules = Array.isArray(d.managedAppPermissions) ? d.managedAppPermissions as Array<Record<string, unknown>> : [];
    const without = rules.filter((r) => !(r.applicationId === applicationId && r.permission === permission));
    return { ...d, managedAppPermissions: state === 'default' ? without : [...without, { applicationId, permission, state }] };
  });
  const appPermissionState = (applicationId: number, permission: string): string => {
    const rules = Array.isArray(draft.managedAppPermissions) ? draft.managedAppPermissions as Array<Record<string, unknown>> : [];
    return String(rules.find((r) => r.applicationId === applicationId && r.permission === permission)?.state ?? 'default');
  };

  function requestSave() {
    saving.retry();
    if (backgroundUploading) {
      saving.fail('Image still uploading', 'Wait for the selected background image to finish uploading before saving.');
      return;
    }
    if (!trimName(String(draft.name ?? ''))) {
      setNameError('Give the configuration a name.');
      saving.fail('Name required', 'Give the configuration a name.');
      scrollToProblem(nameRef.current);
      return;
    }
    if (!appsReady) {
      saving.fail('Still loading', 'The assigned apps are still loading — try again in a moment.');
      return;
    }
    if (!organizationValidation.valid) {
      saving.fail(
        intl.formatMessage(organizationMessages.toastTitle),
        intl.formatMessage(organizationMessages.toastBody),
      );
      scrollToProblem(document.getElementById('identity'));
      return;
    }
    if (pinProblem) {
      saving.fail('Check the exit PIN', pinProblem);
      scrollToProblem(document.querySelector<HTMLInputElement>(`[aria-labelledby="${ids}-password"]`) ?? document.getElementById('kiosk'));
      return;
    }
    if (!kioskTitleValidation.valid) {
      const msg =
        kioskTitleValidation.problem === 'empty'
          ? intl.formatMessage(kioskTitleMessages.empty)
          : kioskTitleValidation.problem === 'tooLong'
            ? intl.formatMessage(kioskTitleMessages.tooLong)
            : intl.formatMessage(kioskTitleMessages.invalid);
      saving.fail(intl.formatMessage(kioskTitleMessages.toastTitle), msg);
      scrollToProblem(
        document.querySelector<HTMLInputElement>(`[aria-labelledby="${ids}-kioskTitle"]`) ??
          document.getElementById('kiosk'),
      );
      return;
    }
    if (!systemUpdateValidation.valid) {
      saving.fail(intl.formatMessage(updatesInvalid.toastTitle), intl.formatMessage(updatesInvalid.toastBody));
      scrollToProblem(document.getElementById('updates'));
      return;
    }
    if (privateDnsInvalid) {
      saving.fail(intl.formatMessage(privateDnsInvalidMsg.toastTitle), intl.formatMessage(privateDnsInvalidMsg.toastBody));
      scrollToProblem(
        document.querySelector<HTMLInputElement>(`[aria-labelledby="${ids}-privateDns-host"]`) ??
          document.getElementById('network'),
      );
      return;
    }
    if (passwordKeyguardConflict) {
      saving.fail(
        intl.formatMessage(passwordPolicyInvalidMsg.conflictTitle),
        intl.formatMessage(passwordPolicyInvalidMsg.conflictBody),
      );
      scrollToProblem(
        document.querySelector<HTMLElement>(`[aria-labelledby="${ids}-passwordPolicy-complexity"]`) ??
          document.getElementById('security'),
      );
      return;
    }
    if (!passwordPolicyValidation.valid) {
      saving.fail(
        intl.formatMessage(passwordPolicyInvalidMsg.toastTitle),
        intl.formatMessage(passwordPolicyInvalidMsg.toastBody),
      );
      scrollToProblem(
        document.querySelector<HTMLInputElement>(`[aria-labelledby="${ids}-passwordPolicy-maxTimeToLockSec"]`) ??
          document.getElementById('security'),
      );
      return;
    }
    if (!systemSettingsValidation.valid) {
      saving.fail(intl.formatMessage(systemInvalid.toastTitle), intl.formatMessage(systemInvalid.toastBody));
      scrollToProblem(document.getElementById('security'));
      return;
    }
    // The Extra QR parameters are stored as one JSON object: typed text that can't be read as one isn't saved.
    if (qrEdited && storedQrParameters(draft.qrParameters) == null) {
      saving.fail(intl.formatMessage(qrInvalid.toastTitle), intl.formatMessage(qrInvalid.toastBody));
      scrollToProblem(
        document.querySelector<HTMLTextAreaElement>(`[aria-labelledby="${ids}-qrParameters"]`) ?? document.getElementById('enrollment'),
      );
      return;
    }
    const invalid = host.validate();
    if (invalid) {
      saving.fail(`Fix ${plural(invalid.problems, 'problem')} before saving`, `${invalid.title}: ${invalid.message}`);
      scrollToProblem(document.getElementById(invalid.anchor));
      return;
    }
    // deviceCount null = unknown -> confirm anyway (fail closed); 0 = no device will re-apply.
    if (kioskKeys.length > 0 && deviceCount !== 0) {
      setConfirmKeys(kioskKeys);
      return;
    }
    void doSave();
  }

  async function doSave() {
    if (backgroundUploading) return;
    setBusy(true);
    try {
      // The whole configuration goes back (the server replaces every column and list), with the name as validated.
      // Its `extensions` are the loaded ones, with the namespaces the sections changed on top (saveConfiguration).
      const name = trimName(String(draft.name ?? ''));
      // Edited Extra QR parameters go as one JSON object (save() stops typed text that can't be read as one), and so
      // do stored ones still in the members form. Otherwise the stored text goes back as it is: an object untouched,
      // unreadable text for the Enroll page to leave out and say so.
      const qrObject = qrEdited || !String(draft.qrParameters ?? '').trim().startsWith('{') ? storedQrParameters(draft.qrParameters) : null;
      const qrParameters = qrObject == null ? draft.qrParameters : qrObject || null;
      let toSave =
        systemUpdateDraft != null || changed.has('systemUpdate')
          ? writeSystemUpdatePolicy(draft, systemUpdateValidation.normalized)
          : draft;
      if (organizationDraft != null || changed.has('organization')) {
        toSave = writeOrganizationPolicy(toSave, organizationValidation.normalized);
      }
      if (readKioskTitle(draft) !== null || changed.has('kioskTitle')) {
        toSave = writeKioskTitle(toSave, kioskTitleValidation.normalized);
      }
      if (draft.policies?.passwordPolicy !== undefined || changed.has('passwordPolicy')) {
        toSave = writePasswordPolicy(toSave, passwordPolicyValidation.normalized);
      }
      if (draft.policies?.privateDns !== undefined || changed.has('privateDns')) {
        toSave = writePrivateDnsPolicy(toSave, privateDnsValidation.normalized);
      }
      if (systemSettingsDraft != null || changed.has('system')) {
        toSave = writeSystemSettingsPolicy(toSave, systemSettingsValidation.normalized);
      }
      await saveConfiguration({ ...toSave, name, qrParameters, extensions: baseline.extensions }, host.changed);
      // A new configuration has no devices yet.
      if (isNew) toast.push('ok', 'Configuration created', name);
      else toast.push('ok', 'Configuration saved', intl.formatMessage(configReachMessages.saved, { name }));
      const watch: ConfigWatch | undefined =
        initial.id != null ? { id: initial.id, until: Date.now() + WATCH_MS } : undefined;
      guard.exit(paths.configurations, watch ? { watch } : undefined);
    } catch (e) {
      // A plugin's validator (or core's own checks) refused the sections' data: say why, in the toast and the sections.
      const refused = extensionErrorsOf(e);
      if (refused) {
        host.showServerErrors(refused);
        saving.fail('Save failed', refused.map((r) => r.message).join(' '));
        setBusy(false);
        return;
      }
      const dup = duplicateName(intl, e);
      if (dup) setNameError(dup);
      saving.fail('Save failed', dup ?? apiErrorText(e));
      setBusy(false);
    }
  }

  function discard() {
    // Back to the loaded values; the leave guard then drops its extra history entry by itself.
    const baseMode = readKioskTitleMode(baseline);
    setDraft(baseline);
    setKioskTitleMode(baseMode);
    setCustomKioskTitle(baseMode === 'custom' ? (readKioskTitle(baseline) ?? '') : '');
    setTitleKept(false);
    setDiscards((n) => n + 1);
    setNameError(null);
    host.reset();
  }

  // ---- rows ----
  const pinWarn = pinProblem
    ? `${pinProblem} Devices on this configuration keep the PIN they have until you save.`
    : defaultPin
    ? readOnly
      ? 'This template uses a well-known default PIN. Duplicate it, set your own PIN, and move its devices to the copy.'
      : 'This is a well-known default PIN: anyone who knows it can leave kiosk. Choose one only your staff know.'
    : noPin
      ? readOnly
        ? 'This template has no exit PIN. Duplicate it, set a PIN, and move its devices to the copy.'
        : 'No exit PIN: agents before 0.3.6 let anyone leave kiosk; later ones have no exit on the device. Set one.'
      : legacyPin
        ? 'This PIN was saved before exit PINs had to be 6 to 12 digits. Devices keep using it, but it is easier to guess. Set a new one.'
        : null;

  const kioskTitleError = kioskTitleInvalid
    ? kioskTitleValidation.problem === 'empty'
      ? intl.formatMessage(kioskTitleMessages.empty)
      : kioskTitleValidation.problem === 'tooLong'
        ? intl.formatMessage(kioskTitleMessages.tooLong)
        : intl.formatMessage(kioskTitleMessages.invalid)
    : null;

  const kioskTitleOff = !kioskOn && !titleOut;
  const selectKioskTitleMode = (mode: KioskTitleMode) => {
    setKioskTitleMode(mode);
    if (mode === 'default') {
      setDraft((d) => writeKioskTitle(d, null));
    } else if (mode === 'hidden') {
      setDraft((d) => writeKioskTitle(d, ''));
    } else {
      setDraft((d) => writeKioskTitle(d, customKioskTitle.trim() === '' ? null : customKioskTitle));
      queueMicrotask(() => kioskTitleInputRef.current?.focus());
    }
  };

  const kioskTitleRow = (
    <FieldRow
      key="kioskTitle"
      id={`${ids}-kioskTitle`}
      label={intl.formatMessage(kioskTitleMessages.label)}
      help={intl.formatMessage(kioskTitleMessages.help)}
      adornment={
        <>
          <AgentTag version="0.7.0" />
          {changed.has('kioskTitle') && !readOnly ? <ChangedChip /> : null}
        </>
      }
      disabled={kioskTitleOff}
      className="v2-cfged-row--under"
      below={
        kioskTitleError && !kioskTitleOff ? (
          <Callout tone="alert" icon={<IconWarning size={16} />}>
            {kioskTitleError}
          </Callout>
        ) : undefined
      }
    >
      {({ labelId, helpId }) => (
        <div className="v2-cfged-ktitle">
          <Segmented<KioskTitleMode>
            aria-label={intl.formatMessage(kioskTitleMessages.modeLabel)}
            aria-describedby={helpId}
            value={kioskTitleMode}
            disabled={readOnly || kioskTitleOff}
            onChange={selectKioskTitleMode}
            options={[
              { value: 'default', label: intl.formatMessage(kioskTitleMessages.modeDefault) },
              { value: 'custom', label: intl.formatMessage(kioskTitleMessages.modeCustom) },
              { value: 'hidden', label: intl.formatMessage(kioskTitleMessages.modeHidden) },
            ]}
          />
          {kioskTitleMode === 'custom' ? (
            <Input
              ref={kioskTitleInputRef}
              className="v2-cfged-ctl v2-cfged-ctl--wide"
              aria-labelledby={labelId}
              aria-describedby={helpId}
              placeholder={intl.formatMessage(kioskTitleMessages.placeholder)}
              value={customKioskTitle}
              disabled={readOnly || kioskTitleOff}
              tone={kioskTitleError && !kioskTitleOff ? 'invalid' : undefined}
              onChange={(e) => {
                const next = e.target.value;
                setCustomKioskTitle(next);
                setDraft((d) => writeKioskTitle(d, next.trim() === '' ? null : next));
              }}
            />
          ) : null}
        </div>
      )}
    </FieldRow>
  );

  const row = (key: string, opts: { divider?: boolean } = {}) => {
    if (key === 'kioskTitle') return kioskTitleRow;
    const def = FIELD[key];
    if (!def) return null;
    // A PIN kept out of the fold stays editable with kiosk off, so it can be fixed, cleared or retyped key by key.
    const off = def.kioskOnly === true && !kioskOn && !(key === 'password' && pinOut);
    const label = def.labelMessage ? intl.formatMessage(def.labelMessage) : def.label;
    const help = HELP[key] ?? (def.helpMessage ? intl.formatMessage(def.helpMessage) : def.help);
    const more = def.moreMessage ? intl.formatMessage(def.moreMessage) : def.more;
    let qrNote: { tone: 'alert' | 'warn'; text: string } | null = null;
    if (key === 'qrParameters') {
      const parsed = parseExtraQrParameters(draft.qrParameters);
      const unused = qrParametersLeftOut(draft.qrParameters);
      const unchecked = extrasUnchecked(parsed.entries, true).map((k) => k.slice(QR_EXTRA_PREFIX.length));
      const notes = [
        ...(['wifi', 'protected', 'unsupported', 'invalid'] as const).map((why) =>
          unused[why].length ? intl.formatMessage(qrUnused[why], { keys: unused[why].join(', ') }) : null,
        ),
        unchecked.length ? intl.formatMessage(qrUnchecked, { keys: unchecked.join(', ') }) : null,
      ].filter((x): x is string => !!x);
      // "Fix it to save" only when the save is stopped: stored text nobody edited is saved back as it is.
      if (parsed.error) {
        qrNote = qrEdited && !readOnly
          ? { tone: 'alert', text: intl.formatMessage(qrInvalid.note) }
          : { tone: 'warn', text: intl.formatMessage(qrInvalid.stored) };
      }
      else if (notes.length) qrNote = { tone: 'warn', text: notes.join(' ') };
    }
    // The PIN callout asks for a new PIN, which a disabled row (kiosk off) cannot take; the nav still flags it.
    const fieldValue = readConfigField(draft, def);
    const showPinWarn = key === 'password' && pinWarn != null && (readOnly || !off);
    const showHazard = def.hazard != null && !off && ((def.hazard !== 'adb' && def.hazard !== 'usb' && def.hazard !== 'clock') || fieldValue === false);
    const showUsbDebuggingKioskWarn = key === 'usbDebugging' && !off && kioskOn && fieldValue === true;
    const replaced = def.replacedBy;
    const replacedNote = replaced ? (
      <p className="v2-cfged-hw__replaced">
        <FormattedMessage
          id="configEditor.legacy.replacedBy"
          defaultMessage="Use {target} instead."
          values={{
            target: (
              <a
                className="v2-cfged-hw__replaced-link"
                href={`#${replaced.section}`}
                onClick={(e) => {
                  e.preventDefault();
                  if (replaced.section === 'kiosk' && !kioskOn && !kioskShown) {
                    setKioskShown(true);
                    setPendingJump({ target: replaced, seq: ++jumpSeqRef.current });
                  } else {
                    jumpToReplacement(replaced);
                  }
                }}
              >
                {intl.formatMessage(replaced.labelMessage)}
              </a>
            ),
          }}
        />
      </p>
    ) : null;
    const below = showPinWarn ? (
      <Callout tone={pinProblem ? 'alert' : 'warn'} icon={<IconWarning size={16} />}>
        {pinWarn}
      </Callout>
    ) : qrNote ? (
      <Callout tone={qrNote.tone} icon={<IconWarning size={16} />}>
        {qrNote.text}
      </Callout>
    ) : showUsbDebuggingKioskWarn ? (
      <Callout tone="warn" icon={<IconWarning size={16} />}>
        {intl.formatMessage(usbDebuggingKioskWarn)}
      </Callout>
    ) : null;
    return (
      <FieldRow
        key={key}
        id={`${ids}-${key}`}
        label={label}
        help={help}
        adornment={
          more || def.agent || def.minApi || (changed.has(key) && !readOnly) ? (
            <>
              {more ? <FieldMore label={label} more={more} /> : null}
              {def.agent ? <AgentTag version={def.agent} /> : null}
              {def.minApi ? <MinApiTag api={def.minApi} /> : null}
              {changed.has(key) && !readOnly ? <ChangedChip /> : null}
            </>
          ) : undefined
        }
        disabled={off}
        divider={opts.divider}
        className={def.type === 'textarea' ? 'v2-cfged-row--wide' : UNDER_LABEL.has(key) ? 'v2-cfged-row--under' : undefined}
        below={
          below || showHazard || replacedNote ? (
            <>
              {below}
              {showHazard && def.hazard ? <PolicyHazardBanner hazard={def.hazard} /> : null}
              {replacedNote}
            </>
          ) : undefined
        }
      >
        {({ labelId, helpId }) => (
          <FieldControl
            def={def}
            value={readConfigField(draft, def)}
            stored={readConfigField(baseline, def)}
            onChange={(v) => set(key, v)}
            disabled={readOnly}
            labelId={labelId}
            helpId={helpId}
            apps={apps}
            assigned={allowed}
            tone={showPinWarn ? (pinProblem ? 'invalid' : 'warn') : qrNote ? (qrNote.tone === 'alert' ? 'invalid' : 'warn') : undefined}
          />
        )}
      </FieldRow>
    );
  };

  async function uploadBackgroundImage(picked: File) {
    const typeProblem = kioskImageProblem({ type: picked.type, size: 0 });
    if (typeProblem) {
      toast.push('err', 'Image not used', typeProblem);
      return;
    }
    setBackgroundUploading(true);
    try {
      // At most 3840 px along its long edge (drawn upright when scaled); the server removes the metadata.
      let file: File;
      try {
        file = (await normalizeKioskImage(picked)).file;
      } catch (e) {
        toast.push('err', 'Image not used', apiErrorText(e) || 'The image could not be read.');
        return;
      }
      const problem = kioskImageProblem(file);
      if (problem) {
        toast.push('err', 'Image not used', problem);
        return;
      }
      // Hosted under a name from its content: an edited image with the same file name doesn't clash with the old one.
      const name = kioskImageUploadName(file.name, await kioskImageContentId(file));
      const temporary = await uploadRawFile(new File([file], name, { type: file.type }));
      const saved = await commitUpload(temporary.serverPath);
      if (saved.id == null) throw new Error('The server did not return the uploaded image identity.');
      // URL and checksum are server-canonicalized on save. Clearing the old values avoids a stale preview payload.
      // Another image: its own focal point starts at the centre (Fill or Fit stays as chosen).
      setDraft((d) => ({
        ...d,
        backgroundImageAction: 'replace',
        backgroundImageFileId: saved.id,
        backgroundImageUrl: undefined,
        backgroundImageSha256: undefined,
        backgroundImageFocalX: 0.5,
        backgroundImageFocalY: 0.5,
      }));
      toast.push('ok', 'Background image uploaded', 'Check the preview, then save and apply the configuration to use it in kiosk.');
    } catch (e) {
      toast.push('err', 'Image upload failed', kioskImageErrorText(e));
    } finally {
      setBackgroundUploading(false);
    }
  }

  const backgroundFileId = draft.backgroundImageFileId as number | null | undefined;
  const backgroundInfo = useKioskBackgroundInfo(kioskOn ? backgroundFileId : null);
  // The preview's apps are the device's: the kiosk this draft sends (configuredKiosk, as config.apply builds it), so the
  // main app first, then by package, each package once, all of them; a single-app kiosk pins its app instead of a grid.
  const draftKiosk = useMemo(() => (kioskOn ? configuredKiosk(draft as Configuration, allowed) : null), [kioskOn, draft, allowed]);
  const kioskAppNames = useMemo(() => draftKiosk?.apps.map((a) => a.name) ?? [], [draftKiosk]);
  const pinnedApp = draftKiosk?.mode === 'single' ? (draftKiosk.apps[0]?.name ?? draftKiosk.pinPackage) : undefined;

  const imageFitMode: FitMode = draft.backgroundImageFit === 'fit' ? 'fit' : 'fill';
  const focalX = typeof draft.backgroundImageFocalX === 'number' ? draft.backgroundImageFocalX : 0.5;
  const focalY = typeof draft.backgroundImageFocalY === 'number' ? draft.backgroundImageFocalY : 0.5;
  const imageFocal = useMemo(() => ({ x: focalX, y: focalY }), [focalX, focalY]);

  const bgLabel = 'Background image';
  const backgroundImageRow = kioskOn ? (
    <FieldRow
      id={`${ids}-backgroundImage`}
      className="v2-cfged-row--under"
      label={bgLabel}
      help="A PNG, JPEG or WebP photo behind the kiosk launcher."
      adornment={
        <>
          <FieldMore label={bgLabel} more="Where the image can’t be shown, the background color is used." />
          <AgentTag version={KIOSK_IMAGE_AGENT} />
          {changed.has('backgroundImageFileId') && !readOnly ? <ChangedChip /> : null}
        </>
      }
      disabled={readOnly}
      below={
        <>
          <KioskBackgroundHow />
          {backgroundInfo.info ? (
            <div className="v2-cfged-kbg">
              <KioskPlacement
                src={hostedPath(backgroundInfo.info.url)}
                width={backgroundInfo.info.width}
                height={backgroundInfo.info.height}
                fit={imageFitMode}
                focal={imageFocal}
                disabled={readOnly}
                onFit={(v) => setDraft((d) => ({ ...d, backgroundImageFit: v }))}
                onFocal={(f) => setDraft((d) => ({ ...d, backgroundImageFocalX: f.x, backgroundImageFocalY: f.y }))}
              />
              <KioskBackgroundPreview
                src={hostedPath(backgroundInfo.info.url)}
                width={backgroundInfo.info.width}
                height={backgroundInfo.info.height}
                colours={kioskColours(draft.backgroundColor as string | undefined, draft.textColor as string | undefined)}
                appNames={kioskAppNames}
                pinned={pinnedApp}
                exitVisible={draft.kioskExit === true}
                iconSize={draft.iconSize as string | undefined}
                title={readNormalizedKioskTitle(draft)}
                fit={imageFitMode}
                focal={imageFocal}
              />
            </div>
          ) : null}
        </>
      }
    >
      {({ labelId }) => (
        <KioskBackgroundField
          fileId={backgroundFileId}
          info={backgroundInfo.info}
          error={backgroundInfo.error}
          legacyUrl={draft.backgroundImageUrl as string | undefined}
          readOnly={readOnly}
          uploading={backgroundUploading}
          showHow={false}
          onFile={(file) => void uploadBackgroundImage(file)}
          onRemove={() => setDraft((d) => ({
            ...d,
            backgroundImageAction: 'remove',
            backgroundImageFileId: null,
            backgroundImageUrl: undefined,
            backgroundImageSha256: undefined,
          }))}
          onBrowse={() => setGalleryOpen(true)}
          labelId={labelId}
        />
      )}
    </FieldRow>
  ) : null;
  const gallery = kioskOn ? (
    <KioskGallery
      open={galleryOpen}
      onClose={() => setGalleryOpen(false)}
      currentFileId={backgroundFileId}
      canDelete={mayDeleteFiles}
      onChoose={(item) => {
        setDraft((d) => ({
          ...d,
          backgroundImageAction: 'replace',
          backgroundImageFileId: item.fileId,
          backgroundImageUrl: undefined,
          backgroundImageSha256: undefined,
          backgroundImageFocalX: item.fileId === backgroundFileId ? d.backgroundImageFocalX : 0.5,
          backgroundImageFocalY: item.fileId === backgroundFileId ? d.backgroundImageFocalY : 0.5,
        }));
        setGalleryOpen(false);
        toast.push('ok', 'Background image chosen', `${item.name}. Save and apply the configuration to use it in kiosk.`);
      }}
    />
  ) : null;

  const matrixItems = (keys: readonly string[]): TriStateMatrixItem[] =>
    keys
      .map((key): TriStateMatrixItem | null => {
        const def = FIELD[key];
        if (!def) return null;
        const fieldValue = readConfigField(draft, def) as boolean | null | undefined;
        const showHazard =
          def.hazard != null &&
          ((def.hazard !== 'adb' && def.hazard !== 'usb' && def.hazard !== 'clock') || fieldValue === false);
        const showUsbDebuggingKioskWarn = key === 'usbDebugging' && kioskOn && fieldValue === true;
        const below =
          showUsbDebuggingKioskWarn || showHazard ? (
            <>
              {showUsbDebuggingKioskWarn ? (
                <Callout tone="warn" icon={<IconWarning size={16} />}>
                  {intl.formatMessage(usbDebuggingKioskWarn)}
                </Callout>
              ) : null}
              {showHazard && def.hazard ? <PolicyHazardBanner hazard={def.hazard} /> : null}
            </>
          ) : undefined;
        return {
          def,
          value: fieldValue,
          changed: changed.has(key),
          help: HELP[key],
          below,
        };
      })
      .filter((item): item is TriStateMatrixItem => item !== null);

  const renderItems = (items: Item[]) =>
    items.map((it) => {
      if (typeof it === 'string') return row(it);
      const text = 'eyebrowMessage' in it ? intl.formatMessage(it.eyebrowMessage) : it.eyebrow;
      const key = 'eyebrowMessage' in it ? it.eyebrowMessage.id : it.eyebrow;
      return <ConfigBandHeader key={key} id={it.id} title={text} />;
    });

  // Kiosk mode off: the kiosk rows fold into one line. Both wrappers move at once, the line closing as the rows open.
  const kioskRows = LAYOUT.kiosk.filter(
    (it) => it !== 'kioskMode' && !(pinOut && it === 'password') && !(titleOut && it === 'kioskTitle'),
  );
  const kioskSwitch = () => document.querySelector<HTMLElement>(`[aria-labelledby="${ids}-kioskMode"]`);
  const kioskBody = (
    <>
      {row('kioskMode')}
      {pinOut ? row('password') : null}
      {titleOut ? row('kioskTitle') : null}
      <div className={`v2-cfged-grow v2-cfged-fold${kioskOn ? '' : ' is-open'}`} inert={kioskOn}>
        <div className="v2-cfged-grow__in">
          <div className="v2-cfged-fold__line">
            <span className="v2-cfged-fold__text">
              {intl.formatMessage(kioskFolded, { count: kioskRows.filter((it) => typeof it === 'string').length + 1 })}
            </span>
            {readOnly ? null : (
              <Button
                size="sm"
                onClick={() => {
                  set('kioskMode', true);
                  kioskSwitch()?.focus();
                }}
              >
                {intl.formatMessage(kioskFold.turnOn)}
              </Button>
            )}
            <Button
              size="sm"
              aria-expanded={kioskShown}
              aria-controls={`${ids}-kioskrows`}
              onClick={() => setKioskShown(!kioskShown)}
            >
              {intl.formatMessage(kioskShown ? kioskFold.hide : kioskFold.show)}
            </Button>
          </div>
        </div>
      </div>
      <div
        id={`${ids}-kioskrows`}
        className={`v2-cfged-grow v2-cfged-kx${kioskOpen ? ' is-open' : ''}`}
        inert={!kioskOpen}
      >
        <div className="v2-cfged-grow__in">
          {kioskOn ? (
            <LiveKioskPolicyPreview
              draft={draft as Configuration}
              colours={kioskColours(draft.backgroundColor as string | undefined, draft.textColor as string | undefined)}
              appNames={kioskAppNames}
              pinned={pinnedApp}
              image={
                backgroundInfo.info
                  ? {
                      src: hostedPath(backgroundInfo.info.url),
                      width: backgroundInfo.info.width,
                      height: backgroundInfo.info.height,
                      fit: imageFitMode,
                      focal: imageFocal,
                    }
                  : null
              }
            />
          ) : null}
          {renderItems(kioskRows)}
          {backgroundImageRow}
          {row('backgroundImageUrl')}
          {gallery}
        </div>
      </div>
    </>
  );

  const section = (id: 'kiosk' | 'network' | 'security' | 'enrollment', title: string) => {
    const activeBadge =
      id === 'network' && networkTotalEnforced > 0 ? (
        <Badge tone="warn" size="sm" className="v2-num">
          {intl.formatMessage(bandCountMessages.rulesActive, { count: networkTotalEnforced })}
        </Badge>
      ) : id === 'security' && securityTotalEnforced > 0 ? (
        <Badge tone="warn" size="sm" className="v2-num">
          {intl.formatMessage(bandCountMessages.rulesActive, { count: securityTotalEnforced })}
        </Badge>
      ) : undefined;
    return (
      <Card as="section" id={id} padding="rows" aria-labelledby={`${ids}-${id}-h`}>
        <CardHeader titleId={`${ids}-${id}-h`} title={title} subtitle={SECTION_SUB[id]} actions={activeBadge} spacing={12} />
        {id === 'kiosk' ? (
          kioskBody
        ) : id === 'network' ? (
          <>
            <ConfigBandHeader
              id="network-wireless"
              first
              title={intl.formatMessage(bandMessages.networkWireless)}
              meta={intl.formatMessage(bandCountMessages.enforcedCount, { count: wirelessEnforced })}
              metaTone={wirelessEnforced > 0 ? 'neutral' : 'idle'}
            />
            <TriStateMatrix
              items={matrixItems(NETWORK_WIRELESS_KEYS)}
              idPrefix={ids}
              disabled={readOnly}
              onChange={(k, v) => set(k, v)}
            />
            <ConfigBandHeader
              id="network-cellular"
              title={intl.formatMessage(networkGroupMessages.cellular)}
              meta={intl.formatMessage(bandCountMessages.enforcedCount, { count: cellularEnforced })}
              metaTone={cellularEnforced > 0 ? 'neutral' : 'idle'}
            />
            <TriStateMatrix
              items={matrixItems(NETWORK_CELLULAR_KEYS)}
              idPrefix={ids}
              disabled={readOnly}
              onChange={(k, v) => set(k, v)}
            />
            <ConfigBandHeader
              id="network-location"
              title={intl.formatMessage(networkGroupMessages.locationAndConnectivity)}
              meta={locationManaged > 0 ? intl.formatMessage(bandCountMessages.enforcedCount, { count: locationManaged }) : undefined}
            />
            <TriStateMatrix
              items={matrixItems(['locationServices'])}
              idPrefix={ids}
              disabled={readOnly}
              onChange={(k, v) => set(k, v)}
            />
            {row('requestUpdates')}
            {row('connectivityMode')}
            {NETWORK_EXTRA_KEYS.map((k) => row(k))}
            <PrivateDnsControls
              idPrefix={ids}
              bandId="network-dns"
              value={privateDnsDraft}
              rawValue={draft.policies?.privateDns}
              changed={changed.has('privateDns')}
              readOnly={readOnly}
              onChange={(next) => setDraft((d) => writePrivateDnsPolicy(d, next))}
            />
          </>
        ) : id === 'security' ? (
          <>
            <ConfigBandHeader
              id="security-hardware"
              first
              title={intl.formatMessage(bandMessages.securityHardware)}
              meta={intl.formatMessage(bandCountMessages.enforcedCount, { count: hardwareEnforced })}
              metaTone={hardwareEnforced > 0 ? 'neutral' : 'idle'}
            />
            <TriStateMatrix
              items={matrixItems(SECURITY_HARDWARE_KEYS)}
              idPrefix={ids}
              disabled={readOnly}
              onChange={(k, v) => set(k, v)}
            />
            <ConfigBandHeader
              id="security-apps"
              title={intl.formatMessage(bandMessages.securityApps)}
              meta={intl.formatMessage(bandCountMessages.enforcedCount, { count: appsLocksEnforced })}
              metaTone={appsLocksEnforced > 0 ? 'neutral' : 'idle'}
            />
            <TriStateMatrix
              items={matrixItems(SECURITY_APPS_KEYS)}
              idPrefix={ids}
              disabled={readOnly}
              onChange={(k, v) => set(k, v)}
            />
            <ConfigBandHeader
              id="security-locks"
              title={intl.formatMessage(bandMessages.securityLocks)}
              meta={intl.formatMessage(bandCountMessages.enforcedCount, { count: deviceLocksEnforced })}
              metaTone={deviceLocksEnforced > 0 ? 'neutral' : 'idle'}
            />
            <TriStateMatrix
              items={matrixItems(SECURITY_LOCKS_KEYS)}
              idPrefix={ids}
              disabled={readOnly}
              onChange={(k, v) => set(k, v)}
            />
            {SECURITY_EXTRA_KEYS.map((k) => row(k))}
            <PasswordPolicyControls
              idPrefix={ids}
              bandId="security-passcode"
              value={passwordPolicyDraft}
              rawValue={draft.policies?.passwordPolicy}
              changed={changed.has('passwordPolicy')}
              keyguardConflict={passwordKeyguardConflict}
              readOnly={readOnly}
              resetKey={discards}
              onChange={(next) => setDraft((d) => writePasswordPolicy(d, next))}
            />
            <SystemSettingsControls
              value={systemSettingsDraft}
              baseline={systemSettingsBaseline}
              readOnly={readOnly}
              dateTimeBandId="security-datetime"
              displayBandId="security-display"
              dateTimeManaged={dateTimeManaged}
              dateTimeRow={
                <TriStateMatrix
                  items={matrixItems(['dateTime'])}
                  idPrefix={ids}
                  disabled={readOnly}
                  onChange={(k, v) => set(k, v)}
                />
              }
              onChange={(next) => setDraft((d) => writeSystemSettingsPolicy(d, next))}
            />
          </>
        ) : (
          renderItems(LAYOUT[id])
        )}
      </Card>
    );
  };

  const legacyGroups = GROUP_ORDER.map((g) => ({ group: g, fields: LEGACY_FIELDS.filter((f) => f.group === g) })).filter(
    (x) => x.fields.length > 0,
  );

  // ---- header ----
  const savedName = isNew ? NEW_TITLE : String(baseline.name ?? '');
  const usedBy = usedByLine(syncRow);
  let subtitle: ReactNode = null;
  if (isNew) subtitle = base ? `Based on “${base.name}”. Not saved yet.` : 'Not saved yet.';
  else if (usedBy && initial.id != null)
    subtitle = (
      <>
        Used by{' '}
        <Link to={`${paths.devices}?config=${initial.id}`} className="v2-cfged-devlink">
          {plural(usedBy.count, 'device')}
        </Link>
        {usedBy.rest}
      </>
    );
  else if (wipedOnly(syncRow) > 0 && initial.id != null)
    subtitle = (
      <>
        Used only by{' '}
        <Link to={`${paths.devices}?status=wiped&config=${initial.id}`} className="v2-cfged-devlink">
          {plural(wipedOnly(syncRow), 'wiped device')}
        </Link>
        .
      </>
    );
  else if (syncKnown) subtitle = 'Not used by any device yet.';

  const saveBlocked = backgroundUploading ? (
    <FormattedMessage id="configs.editor.blocked.uploading" defaultMessage="The background image is still uploading." />
  ) : !appsReady ? (
    <FormattedMessage id="configs.editor.blocked.appsLoading" defaultMessage="The assigned apps haven’t loaded." />
  ) : undefined;

  // Duplicate = the server copy (PUT /configurations/copy), the same path as the list's Duplicate: it copies every
  // setting, the apps, configuration files and app settings of the saved configuration.
  const actions = isNew ? (
    <Button
      size="lg"
      variant="primary"
      onClick={requestSave}
      disabled={!appsReady || backgroundUploading}
      disabledReason={saveBlocked}
      pending={busy}
      pendingLabel="Creating"
    >
      Create configuration
    </Button>
  ) : !canCopy ? null : readOnly ? (
    <Button size="lg" variant="primary" icon={<IconCopy />} onClick={() => setCopying(true)}>
      Duplicate to edit
    </Button>
  ) : (
    <>
      <Button icon={<IconCopy />} onClick={() => setCopying(true)}>
        Duplicate
      </Button>
      <Button variant="danger" icon={<IconTrash />} onClick={() => setDeleting(true)}>
        Delete
      </Button>
    </>
  );

  // ---- save bar sentence ----
  let message: ReactNode;
  if (appsError && !appsReady) message = 'Saving is off until the assigned apps load.';
  else if (!appsReady) message = 'Loading the assigned apps';
  else if (kioskKeys.length > 0 && deviceCount != null && deviceCount > 0)
    message = `Kiosk settings change on ${plural(deviceCount, 'device')}. ${deviceCount === 1 ? 'It re-applies' : 'They re-apply'} kiosk at the next check-in.`;
  else if (kioskKeys.length > 0 && deviceCount == null)
    message = 'Kiosk settings change on the devices that use this configuration, at their next check-in.';
  else if (isNew) message = 'This configuration is not saved yet.';
  else if (syncRow && syncRow.total > 0) message = syncMessage(syncRow, intl);
  else if (wipedOnly(syncRow) > 0) message = `${wipedOnlyLine(syncRow)}.`;
  else if (syncKnown) message = 'No device uses this configuration yet.';

  const orgFieldError = (field: OrganizationFieldKey, problem: TextProblem): string | null => {
    if (readOnly || problem == null) return null;
    if (field === 'name') {
      return intl.formatMessage(problem === 'tooLong' ? organizationMessages.nameTooLong : organizationMessages.nameInvalid);
    }
    if (field === 'lockScreenInfo') {
      return intl.formatMessage(problem === 'tooLong' ? organizationMessages.lockScreenTooLong : organizationMessages.lockScreenInvalid);
    }
    if (field === 'shortSupportMessage') {
      return intl.formatMessage(problem === 'tooLong' ? organizationMessages.shortSupportTooLong : organizationMessages.shortSupportInvalid);
    }
    return intl.formatMessage(problem === 'tooLong' ? organizationMessages.longSupportTooLong : organizationMessages.longSupportInvalid);
  };

  const brandingField = (
    fieldId: string,
    label: string,
    control: (a11y: { id: string; 'aria-describedby'?: string; 'aria-invalid'?: true; tone?: 'invalid' }) => ReactNode,
    opts: { help?: string; error?: string | null; badge?: ReactNode; showChanged?: boolean } = {},
  ) => {
    const helpId = opts.help ? `${fieldId}-help` : undefined;
    const errId = opts.error ? `${fieldId}-err` : undefined;
    const describedBy = [helpId, errId].filter(Boolean).join(' ') || undefined;
    return (
      <div className="v2-field">
        <div className="v2-cfged-labelline">
          <label className="v2-field__label" htmlFor={fieldId}>
            {label}
          </label>
          {opts.badge}
          {opts.showChanged && !readOnly ? <ChangedChip /> : null}
        </div>
        {control({
          id: fieldId,
          'aria-describedby': describedBy,
          'aria-invalid': opts.error ? true : undefined,
          tone: opts.error ? 'invalid' : undefined,
        })}
        {opts.help ? (
          <span id={helpId} className="v2-field__help">
            {opts.help}
          </span>
        ) : null}
        {opts.error ? (
          <span id={errId} className="v2-field__error">
            {opts.error}
          </span>
        ) : null}
      </div>
    );
  };

  // ---- sections ----
  // Core's cards, which its contributions render among the extensions' sections (ext/core/config.tsx).
  const coreParts: Record<CoreConfigSection, ReactNode> = {
    identity: (
      <Card as="section" id="identity" padding="rows" aria-labelledby={`${ids}-identity-h`}>
        <CardHeader
          titleId={`${ids}-identity-h`}
          title="Identity"
          subtitle={intl.formatMessage(bandMessages.identitySubtitle)}
          spacing={12}
        />

        <ConfigBandHeader
          id="identity-console"
          first
          title={intl.formatMessage(bandMessages.consoleIdentity)}
          description={intl.formatMessage(bandMessages.consoleIdentityDesc)}
        />
        <div className="v2-cfged-band-body">
          <div className="v2-cfged-identity">
            {brandingField(
              `${ids}-name`,
              FIELD.name.label,
              (a11y) => (
                <Input
                  ref={nameRef}
                  {...a11y}
                  value={draft.name == null ? '' : String(draft.name)}
                  disabled={readOnly}
                  required
                  onChange={(e) => {
                    set('name', e.target.value);
                    if (nameError) setNameError(null);
                  }}
                />
              ),
              { error: nameError, showChanged: changed.has('name') },
            )}
            {brandingField(
              `${ids}-description`,
              FIELD.description.label,
              (a11y) => (
                <Textarea
                  {...a11y}
                  rows={3}
                  value={draft.description == null ? '' : String(draft.description)}
                  disabled={readOnly}
                  onChange={(e) =>
                    set('description', e.target.value === '' && baseline.description == null ? baseline.description : e.target.value)
                  }
                />
              ),
              { showChanged: changed.has('description') },
            )}
          </div>
        </div>

        <ConfigBandHeader
          id="identity-branding"
          title={intl.formatMessage(bandMessages.deviceBranding)}
          tags={<AgentTag version="0.7.0" />}
          meta={intl.formatMessage(bandCountMessages.fieldsSet, { count: orgSetCount })}
          metaTone={orgSetCount > 0 ? 'ok' : 'idle'}
        />
        <div className="v2-cfged-band-body v2-cfged-branding-body">
          <p className="v2-cfged-org-sub">{intl.formatMessage(organizationMessages.subtitle)}</p>
          <div className="v2-cfged-branding-split">
            <div className="v2-cfged-branding-fields">
              {brandingField(
                `${ids}-org-name`,
                intl.formatMessage(organizationMessages.nameLabel),
                (a11y) => (
                  <Input
                    {...a11y}
                    value={organizationDraft?.name ?? ''}
                    disabled={readOnly}
                    onChange={(e) => setDraft((d) => writeOrganizationField(d, 'name', e.target.value))}
                  />
                ),
                {
                  badge: <MinApiTag api={26} />,
                  help: intl.formatMessage(organizationMessages.nameHelp),
                  error: orgFieldError('name', organizationValidation.fields.name),
                  showChanged: organizationFieldChanged(baseline, draft, 'name'),
                },
              )}
              {brandingField(
                `${ids}-org-lock`,
                intl.formatMessage(organizationMessages.lockScreenLabel),
                (a11y) => (
                  <Textarea
                    {...a11y}
                    rows={2}
                    value={organizationDraft?.lockScreenInfo ?? ''}
                    disabled={readOnly}
                    onChange={(e) => setDraft((d) => writeOrganizationField(d, 'lockScreenInfo', e.target.value))}
                  />
                ),
                {
                  help: intl.formatMessage(organizationMessages.lockScreenHelp),
                  error: orgFieldError('lockScreenInfo', organizationValidation.fields.lockScreenInfo),
                  showChanged: organizationFieldChanged(baseline, draft, 'lockScreenInfo'),
                },
              )}
              {brandingField(
                `${ids}-org-short`,
                intl.formatMessage(organizationMessages.shortSupportLabel),
                (a11y) => (
                  <Textarea
                    {...a11y}
                    rows={2}
                    value={organizationDraft?.shortSupportMessage ?? ''}
                    disabled={readOnly}
                    onChange={(e) => setDraft((d) => writeOrganizationField(d, 'shortSupportMessage', e.target.value))}
                  />
                ),
                {
                  help: intl.formatMessage(organizationMessages.shortSupportHelp),
                  error: orgFieldError('shortSupportMessage', organizationValidation.fields.shortSupportMessage),
                  showChanged: organizationFieldChanged(baseline, draft, 'shortSupportMessage'),
                },
              )}
              {brandingField(
                `${ids}-org-long`,
                intl.formatMessage(organizationMessages.longSupportLabel),
                (a11y) => (
                  <Textarea
                    {...a11y}
                    rows={3}
                    value={organizationDraft?.longSupportMessage ?? ''}
                    disabled={readOnly}
                    onChange={(e) => setDraft((d) => writeOrganizationField(d, 'longSupportMessage', e.target.value))}
                  />
                ),
                {
                  help: intl.formatMessage(organizationMessages.longSupportHelp),
                  error: orgFieldError('longSupportMessage', organizationValidation.fields.longSupportMessage),
                  showChanged: organizationFieldChanged(baseline, draft, 'longSupportMessage'),
                },
              )}
            </div>
            <DeviceBrandingPreview
              className="v2-cfged-branding-preview"
              organizationName={organizationDraft?.name}
              lockScreenInfo={organizationDraft?.lockScreenInfo}
              shortSupportMessage={organizationDraft?.shortSupportMessage}
              longSupportMessage={organizationDraft?.longSupportMessage}
            />
          </div>
        </div>
      </Card>
    ),
    apps: (
      <Card as="section" id="apps" padding="rows" aria-labelledby={`${ids}-apps-h`}>
        <CardHeader
          titleId={`${ids}-apps-h`}
          title="Apps"
          subtitle="What gets installed, and which apps the kiosk shows."
          spacing={12}
          actions={
            readOnly ? undefined : (
              <Button size="sm" icon={<IconPlus />} onClick={() => setPickerOpen(true)} disabled={!appsReady || !libraryReady}>
                Add apps
              </Button>
            )
          }
        />
        {library === 'error' ? (
          <div className="v2-cfged-libnote">
            <ErrorState thing="the app library" detail="Apps can’t be added until it loads." onRetry={onRetryLibrary} />
          </div>
        ) : null}
        {row('autoUpdate')}
        <FieldRow
          id={`${ids}-mainAppId`}
          label={FIELD.mainAppId.label}
          help={kioskOn ? FIELD.mainAppId.help : 'The app the kiosk opens. Turn kiosk mode on to choose one.'}
          adornment={
            kioskOn || (changed.has('mainAppId') && !readOnly) ? (
              <>
                {kioskOn ? (
                  <FieldMore
                    label={FIELD.mainAppId.label}
                    more="Only apps set to Install and shown in kiosk can be chosen."
                  />
                ) : null}
                {changed.has('mainAppId') && !readOnly ? <ChangedChip /> : null}
              </>
            ) : undefined
          }
          disabled={!kioskOn}
          className="v2-cfged-row--under"
        >
          {({ labelId, helpId }) => (
            <AppSelect
              aria-labelledby={labelId}
              aria-describedby={helpId}
              value={draft.mainAppId}
              apps={mainAppChoices}
              assigned={allowed}
              disabled={readOnly}
              onChange={(v) => set('mainAppId', v)}
            />
          )}
        </FieldRow>
        <AssignedApps
          apps={allowed}
          ready={appsReady}
          error={appsError}
          readOnly={readOnly}
          kioskColumn={kioskOn}
          onAction={setAppAction}
          onKioskVisibility={setAppKioskVisibility}
          onRemove={removeApp}
          resetKey={discards}
          renderAppDetails={(app) => {
            if ((app.action ?? 1) !== 1) return null;
            const configured = (Array.isArray(draft.managedAppPermissions) ? draft.managedAppPermissions : [])
              .filter((rule): rule is Record<string, unknown> => !!rule && typeof rule === 'object')
              .filter((rule) => rule.applicationId === app.id && typeof rule.permission === 'string')
              .map((rule) => String(rule.permission));
            const permissions = manageableAppPermissions(app.requestedPermissions, configured);
            if (permissions.length === 0) return null;
            return (
              <details className="v2-cfged-permission-app">
                <summary>Permissions · {permissions.length} available</summary>
                <p>Each device applies what its Android and the app support. Default lifts the override.</p>
                {permissions.map((permission) => (
                  <label className="v2-cfged-permission-app__row" key={permission}>
                    <span>{managedAppPermissionLabel(permission)}</span>
                    {/* The shared Select: the 3:1 input border every select has (componentEdges.test.ts). */}
                    <Select size="sm" aria-label={managedAppPermissionLabel(permission)} value={appPermissionState(app.id, permission)} disabled={readOnly} onChange={(e) => setAppPermission(app.id, permission, e.target.value)}>
                      <option value="default">Default</option><option value="grant">Grant</option><option value="deny">Deny</option>
                    </Select>
                  </label>
                ))}
              </details>
            );
          }}
        />
        <Disclosure className="v2-cfged-apps__note" summary="What On devices does">
          <p>{intl.formatMessage(kioskOn ? legacyCardMessages.appsRemoveNoteKiosk : legacyCardMessages.appsRemoveNote)}</p>
        </Disclosure>
      </Card>
    ),
    updates: (
      <SystemUpdateSection
        value={systemUpdateDraft}
        changed={changed.has('systemUpdate')}
        readOnly={readOnly}
        onChange={(next) => setDraft((d) => writeSystemUpdatePolicy(d, next))}
      />
    ),
    kiosk: section('kiosk', 'Kiosk'),
    network: section('network', 'Network'),
    security: section('security', 'Security and restrictions'),
    enrollment: section('enrollment', 'Enrollment'),
    headwind: (
      <Card as="section" id="headwind" tone="dashed" padding="none" className="v2-cfged-hw" aria-labelledby={`${ids}-hw-h`}>
        <div className="v2-cfged-hw__head">
          <div className="v2-cfged-hw__text">
            <h2 id={`${ids}-hw-h`} className="v2-cfged-h2">
              Legacy launcher settings <span className="v2-cfged-hw__count v2-num">{LEGACY_FIELDS.length}</span>
            </h2>
            <span className="v2-cfged-hw__sub">{intl.formatMessage(legacyCardMessages.subtitle)}</span>
          </div>
          <Button
            size="sm"
            aria-expanded={advanced}
            aria-controls={`${ids}-hw-body`}
            iconEnd={<IconChevronDown className={advanced ? 'v2-cfged-chev is-open' : 'v2-cfged-chev'} />}
            onClick={() => setAdvanced((v) => !v)}
          >
            {advanced ? 'Hide settings' : 'Show settings'}
          </Button>
        </div>
        {advanced ? (
          <div id={`${ids}-hw-body`} className="v2-cfged-hw__body">
            <p className="v2-cfged-hw__note">{LEGACY_NOTE}</p>
            {legacyGroups.map(({ group, fields }) => (
              <div key={group} className="v2-cfged-hw__group">
                <ConfigBandHeader title={group} meta={String(fields.length)} />
                {fields.map((f) => row(f.key))}
              </div>
            ))}
          </div>
        ) : null}
      </Card>
    ),
  };

  return (
    <>
      <PageHeader
        title={savedName}
        docTitle={savedName}
        breadcrumb={crumbs(savedName)}
        titleAdornment={
          readOnly || baseline.kioskMode === true ? (
            <span className="v2-cfged-tags">
              {readOnly ? (
                <Badge tone="neutral" size="md" icon={<IconLockSmall />}>
                  Built-in
                </Badge>
              ) : null}
              {baseline.kioskMode === true ? <Badge size="md">Kiosk</Badge> : null}
            </span>
          ) : undefined
        }
        subtitle={subtitle}
        actions={actions}
        actionsGap={8}
      />

      {readOnly ? (
        <Callout tone="info" icon={<IconInfo size={16} />}>
          A built-in template is view only. Duplicate it to make your own editable copy.
        </Callout>
      ) : null}

      {appsError && !appsReady ? (
        <ErrorState
          thing="this configuration’s assigned apps"
          detail="Saving is off until they load, so the app list isn’t wiped."
          onRetry={() => setAppsAttempt((n) => n + 1)}
        />
      ) : null}

      <SectionLayout nav={<SectionNav aria-label="Sections" items={host.nav} />}>
        <CoreConfigProvider parts={coreParts}>{host.sections}</CoreConfigProvider>

        {readOnly ? null : (
          <StickySaveBar
            count={count}
            message={message}
            onDiscard={discard}
            onSave={requestSave}
            saveLabel={isNew ? 'Create configuration' : 'Save and apply'}
            busy={busy}
            busyLabel={isNew ? 'Creating' : 'Saving'}
            saveDisabled={!appsReady || backgroundUploading}
            saveDisabledReason={saveBlocked}
          />
        )}
      </SectionLayout>

      <AppPickerModal
        open={pickerOpen}
        apps={apps}
        excludeIds={allowedIds}
        onAdd={addApps}
        onClose={() => setPickerOpen(false)}
      />
      <KioskConfirmModal
        keys={confirmKeys}
        count={deviceCount}
        saveDisabled={backgroundUploading}
        saveDisabledReason={saveBlocked}
        onCancel={() => setConfirmKeys(null)}
        onConfirm={() => {
          if (backgroundUploading) return;
          setConfirmKeys(null);
          void doSave();
        }}
      />
      <CopyConfigModal
        source={copying ? initial : null}
        note={count > 0 ? 'Unsaved changes on this page are not copied.' : undefined}
        onClose={() => setCopying(false)}
        onDone={(_name, copyId) => {
          setCopying(false);
          // Open the copy; unsaved edits here still get the leave prompt.
          guard.navigate(copyId != null ? paths.configuration(copyId) : paths.configurations);
        }}
      />
      <DeleteConfigModal
        target={deleting ? initial : null}
        deviceCount={devicesBlockingDelete(syncRow)}
        wipedCount={syncRow?.wiped}
        onClose={() => setDeleting(false)}
        onDeleted={() => {
          setDeleting(false);
          guard.exit(paths.configurations);
        }}
      />
      {guard.dialog}
    </>
  );
}
