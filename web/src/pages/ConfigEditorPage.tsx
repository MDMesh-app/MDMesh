import { useCallback, useEffect, useId, useLayoutEffect, useMemo, useRef, useState, type KeyboardEvent, type ReactNode, type SetStateAction } from 'react';
import { flushSync } from 'react-dom';
import { defineMessage, defineMessages, FormattedMessage, useIntl, type IntlShape, type MessageDescriptor, type NoMessageValues } from 'react-intl';
import { Link, useLocation, useParams, useSearchParams } from 'react-router';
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
  ChangedChip,
  Disclosure,
  EmptyState,
  ErrorState,
  Eyebrow,
  Field,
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
  Segmented,
  Select,
  Skeleton,
  SkeletonFacts,
  StickySaveBar,
  tabIds,
  Textarea,
  useAttempt,
  useLeaveGuard,
  useToast,
  type SectionNavItem,
} from '../ui';
import { cx } from '../ui/cx';
import { keepInPlace } from '../ui/keepInPlace';
import { useKeepCurrentInView, useOverflowFade } from '../ui/useOverflowFade';
import '../ui/Tabs.css';
import { FOCUSABLE } from '../ui/focusPlace';
import { revealAndFocus, scrollToProblem } from '../ui/scrollToProblem';
import { CORE_ACTION_ACCESS, CORE_PAGE_ACCESS } from '../ext/core/access';
import { CoreConfigProvider, type CoreConfigSection } from '../ext/core/config';
import { useConfigSections, type ConfigSectionMeta } from '../ext/hosts/ConfigSections';
import { NoAccess } from '../ext/hosts/RoutePage';
import { usePermission } from '../ext/permissions';
import { paths } from '../routes';
import { AssignedApps } from './configurations/AssignedApps';
import { ConnectivityScheduleControls } from './configurations/ConnectivityScheduleControls';
import { PasswordPolicyControls } from './configurations/PasswordPolicyControls';
import { PrivateDnsControls } from './configurations/PrivateDnsControls';
import { SystemUpdateSection } from './configurations/SystemUpdateSection';
import { SystemSettingsControls } from './configurations/SystemSettingsControls';
import {
  checkInScheduleChanged,
  readCheckInSchedulePolicy,
  validateCheckInScheduleOptional,
  writeCheckInSchedulePolicy,
} from '../data/checkInSchedulePolicy';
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
import { AgentTag, AppSelect, FieldControl, FieldMore, MinApiTag, PolicyGroup } from './configurations/controls';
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
const scheduleInvalidMsg = defineMessages<
  Record<'navMeta' | 'toastTitle' | 'toastBody' | 'saveBarEnrolledUnknown', NoMessageValues> & {
    saveBarEnrolledCount: { count: number };
  }
>({
  navMeta: { id: 'configEditor.schedule.navInvalid', defaultMessage: 'Invalid' },
  toastTitle: { id: 'configEditor.schedule.invalidTitle', defaultMessage: 'Check connectivity schedule' },
  toastBody: {
    id: 'configEditor.schedule.invalidBody',
    defaultMessage: 'Fix the connectivity schedule days or active window before saving.',
  },
  saveBarEnrolledCount: {
    id: 'configEditor.schedule.saveBarEnrolledCount',
    defaultMessage:
      'Connectivity schedule changes on {count, plural, one {# device} other {# devices}} at the next check-in.',
  },
  saveBarEnrolledUnknown: {
    id: 'configEditor.schedule.saveBarEnrolledUnknown',
    defaultMessage:
      'Connectivity schedule changes on devices using this configuration at their next check-in.',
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
  eyebrow: { id: 'configEditor.organization.eyebrow', defaultMessage: 'Organization and lock-screen text' },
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
const conflictMessages = defineMessages({
  body: {
    id: 'configEditor.conflict.body',
    defaultMessage:
      'This configuration was changed elsewhere since you opened it. Reload to see the latest version before saving.',
  },
  reload: { id: 'configEditor.conflict.reload', defaultMessage: 'Reload latest' },
  dismiss: { id: 'configEditor.conflict.dismiss', defaultMessage: 'Dismiss' },
  reloading: { id: 'configEditor.conflict.reloading', defaultMessage: 'Reloading' },
  reloadFailedTitle: { id: 'configEditor.conflict.reloadFailed', defaultMessage: 'Couldn’t reload configuration' },
  reloadEdited: {
    id: 'configEditor.conflict.reloadEdited',
    defaultMessage:
      'A setting changed here while it was loading, so nothing was replaced. Reload again to drop your changes.',
  },
});
const usbDebuggingKioskWarn = defineMessage({
  id: 'configEditor.restrictions.usbDebugging.kioskOnWarning',
  defaultMessage:
    'On with kiosk mode: a computer this device trusted before kiosk started can leave the kiosk. In lock task, new computers can only be trusted during setup or after a PIN exit.',
});
const networkGroupMessages = defineMessages({
  radios: { id: 'configEditor.network.group.radios', defaultMessage: 'Wi-Fi and Bluetooth' },
  cellular: { id: 'configEditor.network.group.cellular', defaultMessage: 'Cellular and calling' },
  locationAndConnectivity: {
    id: 'configEditor.network.group.locationAndConnectivity',
    defaultMessage: 'Location and connectivity',
  },
});
const securityGroupMessages = defineMessages({
  hardwareUsb: { id: 'configEditor.security.group.hardwareUsb', defaultMessage: 'Hardware and USB' },
  appsAccounts: { id: 'configEditor.security.group.appsAccounts', defaultMessage: 'App installs and accounts' },
  deviceLocks: { id: 'configEditor.security.group.deviceLocks', defaultMessage: 'Device locks' },
});
const editorChromeMessages = defineMessages({
  legacyNavLabel: { id: 'configEditor.nav.legacy', defaultMessage: 'Legacy' },
  networkSubtitle: {
    id: 'configEditor.network.subtitle',
    defaultMessage: 'Radios, cellular, location, and connectivity.',
  },
  securitySubtitle: {
    id: 'configEditor.security.subtitle',
    defaultMessage: 'Hardware, app installs, device locks, and system policies.',
  },
  notManagedSummary: {
    id: 'configEditor.policies.notManagedSummary',
    defaultMessage: 'How “Not managed” works',
  },
  filterAriaNetwork: {
    id: 'configEditor.network.filterAria',
    defaultMessage: 'Filter network policies',
  },
  filterAriaSecurity: {
    id: 'configEditor.security.filterAria',
    defaultMessage: 'Filter security policies',
  },
  filterAll: { id: 'configEditor.policies.filterAll', defaultMessage: 'All' },
  filterConfigured: { id: 'configEditor.policies.filterConfigured', defaultMessage: 'Configured' },
  filterEmptyNetwork: {
    id: 'configEditor.network.filterEmpty',
    defaultMessage: 'No network policies are set yet. Everything is currently Not managed.',
  },
  filterEmptySecurity: {
    id: 'configEditor.security.filterEmpty',
    defaultMessage: 'No security policies are set yet. Everything is currently Not managed.',
  },
  filterShowAll: { id: 'configEditor.policies.showAll', defaultMessage: 'Show all' },
  appsDeliveryGroup: { id: 'configEditor.apps.group.delivery', defaultMessage: 'App delivery' },
  appsAssignedGroup: { id: 'configEditor.apps.group.assigned', defaultMessage: 'Assigned apps' },
});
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

type Item = { eyebrow: string } | { eyebrowMessage: MessageDescriptor } | string;

/** Field order and sub-groups; every primary field not listed falls through to the end of its section. */
const LAYOUT: Record<'kiosk' | 'network' | 'security' | 'enrollment', Item[]> = {
  kiosk: [
    'kioskMode',
    { eyebrow: 'Buttons and system screens' },
    'kioskHome',
    'kioskRecents',
    'kioskNotifications',
    'kioskSystemInfo',
    'kioskKeyguard',
    'kioskLockButtons',
    'kioskLockVolume',
    { eyebrow: 'Leaving kiosk mode' },
    'kioskExit',
    'password',
    { eyebrow: 'Launcher look' },
    'kioskTitle',
    'backgroundColor',
    'textColor',
    'iconSize',
  ],
  network: [
    { eyebrowMessage: networkGroupMessages.radios },
    'wifi',
    'wifiRadio',
    'bluetooth',
    'bluetoothSharing',
    { eyebrowMessage: networkGroupMessages.cellular },
    'mobileNetworks',
    'dataRoaming',
    'airplaneMode',
    'tethering',
    'outgoingCalls',
    'sms',
    'networkReset',
    { eyebrowMessage: networkGroupMessages.locationAndConnectivity },
    'locationServices',
    'requestUpdates',
    'connectivityMode',
  ],
  security: [
    { eyebrowMessage: securityGroupMessages.hardwareUsb },
    'camera',
    'usbStorage',
    'usbDataSignaling',
    'usbDebugging',
    { eyebrowMessage: securityGroupMessages.appsAccounts },
    'modifyAccounts',
    'installUnknownSources',
    'uninstallApps',
    { eyebrowMessage: securityGroupMessages.deviceLocks },
    'keyguard',
    'disableScreenshots',
    'disableFactoryReset',
    'disableSafeBoot',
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
  if (checkInScheduleChanged(before, after)) out.add('checkInSchedule');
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

type PolicyFilter = 'all' | 'configured';

/** Horizontal underline section tabs for the configuration editor, reusing the shared `.v2-tabs` system. */
function SectionTabs({
  items,
  idBase,
  active,
  onSelect,
}: {
  items: readonly SectionNavItem[];
  idBase: string;
  active: string;
  onSelect: (id: string) => void;
}) {
  const list = useRef<HTMLDivElement>(null);
  const refs = useRef<Array<HTMLButtonElement | null>>([]);
  const place = useRef<() => void>(() => {});
  useLayoutEffect(() => {
    const el = list.current;
    if (!el) return;
    let frame = 0;
    place.current = () => {
      const on = el.querySelector<HTMLElement>('.v2-tabs__tab.is-selected');
      if (!on) {
        el.removeAttribute('data-indicator');
        return;
      }
      const style = getComputedStyle(on);
      const left = parseFloat(style.paddingLeft) || 0;
      const right = parseFloat(style.paddingRight) || 0;
      el.style.setProperty('--tab-x', `${on.offsetLeft + left}px`);
      el.style.setProperty('--tab-w', `${on.offsetWidth - left - right}px`);
      if (!el.hasAttribute('data-indicator')) {
        el.setAttribute('data-indicator', 'placed');
        frame = requestAnimationFrame(() => el.setAttribute('data-indicator', 'ready'));
      }
    };
    const ro = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(() => place.current());
    ro?.observe(el);
    return () => {
      ro?.disconnect();
      cancelAnimationFrame(frame);
    };
  }, []);
  useLayoutEffect(() => place.current());
  useOverflowFade(list);
  useKeepCurrentInView(list, '.v2-tabs__tab.is-selected');

  const current = items.findIndex((it) => it.id === active);
  const focusable = current >= 0 ? current : 0;

  const onKeyDown = (e: KeyboardEvent<HTMLButtonElement>, i: number) => {
    if (!items.length) return;
    let next = -1;
    if (e.key === 'ArrowRight') next = (i + 1) % items.length;
    else if (e.key === 'ArrowLeft') next = (i - 1 + items.length) % items.length;
    else if (e.key === 'Home') next = 0;
    else if (e.key === 'End') next = items.length - 1;
    if (next < 0) return;
    e.preventDefault();
    refs.current[next]?.focus();
    keepInPlace(list.current);
    onSelect(items[next].id);
  };

  return (
    <div ref={list} role="tablist" aria-label="Sections" className="v2-tabs v2-tabs--tab v2-cfged-tabs">
      {items.map((it, i) => {
        const on = i === current;
        const tone = it.metaTone ?? 'default';
        const { tab: tabId, panel: panelId } = tabIds(idBase, it.id);
        return (
          <button
            key={it.id}
            ref={(el) => {
              refs.current[i] = el;
            }}
            id={tabId}
            type="button"
            role="tab"
            aria-selected={on}
            aria-controls={panelId}
            tabIndex={i === focusable ? 0 : -1}
            className={cx('v2-tabs__tab', on && 'is-selected')}
            onClick={() => {
              keepInPlace(list.current);
              onSelect(it.id);
            }}
            onKeyDown={(e) => onKeyDown(e, i)}
          >
            {it.label}
            {it.meta ? (
              tone === 'default' ? (
                <span className="v2-tabs__count">{it.meta}</span>
              ) : (
                <span className={cx('v2-cfged-tabmeta', `is-${tone}`)}>{it.meta}</span>
              )
            ) : null}
          </button>
        );
      })}
    </div>
  );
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
  const location = useLocation();
  const [selectedSection, setSelectedSection] = useState<string>(
    () => location.hash.replace(/^#/, '') || 'identity',
  );
  const [networkFilter, setNetworkFilter] = useState<PolicyFilter>('all');
  const [securityFilter, setSecurityFilter] = useState<PolicyFilter>('all');
  const syncUrlHash = useCallback(
    (sectionId: string) => {
      if (
        window.location.pathname.endsWith(location.pathname) &&
        window.location.hash !== `#${sectionId}`
      ) {
        window.history.replaceState(window.history.state, '', `#${sectionId}`);
      }
    },
    [location.pathname],
  );
  useEffect(() => {
    setSelectedSection(location.hash.replace(/^#/, '') || 'identity');
  }, [location.hash]);
  useEffect(() => {
    const onHashChange = () => {
      if (!window.location.pathname.endsWith(location.pathname)) return;
      setSelectedSection(window.location.hash.replace(/^#/, '') || 'identity');
    };
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, [location.pathname]);
  const apps = useMemo(() => (Array.isArray(library) ? library : []), [library]);
  const libraryReady = Array.isArray(library);
  const isNew = initial.id == null;
  const readOnly = !isNew && isLocked(initial);
  const [draft, setDraftState] = useState<Configuration>(() => ({ ...initial }));
  // Counts the draft's changes as they are made, for a reload to see whether one came while it waited. The draft
  // itself can't tell: a change made just before the reload's answer isn't drawn yet.
  const draftChanges = useRef(0);
  const setDraft = useCallback((next: SetStateAction<Configuration>) => {
    draftChanges.current++;
    setDraftState(next);
  }, []);
  // The unmodified starting point for change detection. Kept separate from `initial` because the configuration
  // endpoint omits `applications`: once the real assigned apps load, both draft and baseline get them.
  const [baseline, setBaseline] = useState<Configuration>(() => ({ ...initial }));
  const [busy, setBusy] = useState(false);
  const [conflict, setConflict] = useState(false);
  const [reloading, setReloading] = useState(false);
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
    const rowEl = labelEl?.closest<HTMLElement>('.v2-fieldrow') ?? null;
    const sectionEl = document.getElementById(replaced.section);
    const container = rowEl ?? sectionEl;
    if (!container) return;

    let focusTarget: HTMLElement | null = null;
    if (rowEl) {
      const labelled = rowEl.querySelector<HTMLElement>(`[aria-labelledby="${ids}-${replaced.target}"]`);
      if (labelled && labelled.matches(FOCUSABLE) && !labelled.matches(':disabled') && !labelled.closest('[inert]')) {
        focusTarget = labelled;
      } else {
        const insideControl = rowEl.querySelector('.v2-fieldrow__control');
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
      else if (k === 'checkInSchedule') n += sec === 'network' ? 1 : 0;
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
  const checkInScheduleDraft = readCheckInSchedulePolicy(draft);
  const checkInScheduleValidation = useMemo(
    () => validateCheckInScheduleOptional(draft.policies?.checkInSchedule),
    [draft.policies?.checkInSchedule],
  );
  const checkInScheduleInvalid = !readOnly && !checkInScheduleValidation.valid;
  const kioskChanged = changedIn('kiosk');
  const appsChanged = changedIn('apps');
  const hwChanged = changedIn('headwind');
  const coreMeta: Record<CoreConfigSection, ConfigSectionMeta> = {
    identity: {
      meta: organizationInvalid
        ? intl.formatMessage(organizationMessages.navInvalid)
        : changedLabel(changedIn('identity')),
      metaTone: organizationInvalid ? 'alert' : 'default',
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
    },
    network: {
      meta: checkInScheduleInvalid
        ? intl.formatMessage(scheduleInvalidMsg.navMeta)
        : privateDnsInvalid
          ? intl.formatMessage(privateDnsInvalidMsg.navMeta)
          : changedLabel(changedIn('network')),
      metaTone: checkInScheduleInvalid || privateDnsInvalid ? 'alert' : 'default',
    },
    security: {
      meta: passwordPolicyInvalid
        ? intl.formatMessage(passwordPolicyInvalidMsg.navMeta)
        : systemSettingsInvalid
          ? intl.formatMessage(systemInvalid.navMeta)
          : changedLabel(changedIn('security')),
      metaTone: passwordPolicyInvalid || systemSettingsInvalid ? 'alert' : 'default',
    },
    enrollment: { meta: changedLabel(changedIn('enrollment')) },
    headwind: {
      label: intl.formatMessage(editorChromeMessages.legacyNavLabel),
      meta: hwChanged ? changedLabel(hwChanged) : '',
    },
  };
  // Extension sections: their namespaces of `extensions`, read only when the template is or the role may not save.
  const host = useConfigSections({
    draft,
    baseline,
    setDraft,
    readOnly: readOnly || !canSave,
    coreMeta,
    idBase: ids,
    activeSection: selectedSection,
  });
  const activeSection = host.activeSection ?? 'identity';
  const selectSection = useCallback(
    (sectionId: string) => {
      setSelectedSection(sectionId);
      syncUrlHash(sectionId);
    },
    [syncUrlHash],
  );
  const focusSection = useCallback(
    (sectionId: string, getTarget: () => HTMLElement | null) => {
      const needsSwitch = activeSection !== sectionId;
      const needsNetworkUnfilter = sectionId === 'network' && networkFilter !== 'all';
      const needsSecurityUnfilter = sectionId === 'security' && securityFilter !== 'all';
      if (needsSwitch || needsNetworkUnfilter || needsSecurityUnfilter) {
        flushSync(() => {
          if (needsSwitch) setSelectedSection(sectionId);
          if (needsNetworkUnfilter) setNetworkFilter('all');
          if (needsSecurityUnfilter) setSecurityFilter('all');
        });
        if (needsSwitch) syncUrlHash(sectionId);
      }
      scrollToProblem(getTarget());
    },
    [activeSection, networkFilter, securityFilter, syncUrlHash],
  );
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
    if (reloading) return;
    saving.retry();
    if (backgroundUploading) {
      saving.fail('Image still uploading', 'Wait for the selected background image to finish uploading before saving.');
      return;
    }
    if (!trimName(String(draft.name ?? ''))) {
      setNameError('Give the configuration a name.');
      saving.fail('Name required', 'Give the configuration a name.');
      focusSection('identity', () => nameRef.current);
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
      focusSection('identity', () => document.getElementById('identity'));
      return;
    }
    if (pinProblem) {
      saving.fail('Check the exit PIN', pinProblem);
      focusSection(
        'kiosk',
        () => document.querySelector<HTMLInputElement>(`[aria-labelledby="${ids}-password"]`) ?? document.getElementById('kiosk'),
      );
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
      focusSection(
        'kiosk',
        () =>
          document.querySelector<HTMLInputElement>(`[aria-labelledby="${ids}-kioskTitle"]`) ??
          document.getElementById('kiosk'),
      );
      return;
    }
    if (!systemUpdateValidation.valid) {
      saving.fail(intl.formatMessage(updatesInvalid.toastTitle), intl.formatMessage(updatesInvalid.toastBody));
      focusSection('updates', () => document.getElementById('updates'));
      return;
    }
    if (checkInScheduleInvalid) {
      saving.fail(
        intl.formatMessage(scheduleInvalidMsg.toastTitle),
        intl.formatMessage(scheduleInvalidMsg.toastBody),
      );
      focusSection('network', () => document.getElementById(`${ids}-checkInSchedule`) ?? document.getElementById('network'));
      return;
    }
    if (privateDnsInvalid) {
      saving.fail(intl.formatMessage(privateDnsInvalidMsg.toastTitle), intl.formatMessage(privateDnsInvalidMsg.toastBody));
      focusSection(
        'network',
        () =>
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
      focusSection(
        'security',
        () =>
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
      focusSection(
        'security',
        () =>
          document.querySelector<HTMLInputElement>(`[aria-labelledby="${ids}-passwordPolicy-maxTimeToLockSec"]`) ??
          document.getElementById('security'),
      );
      return;
    }
    if (!systemSettingsValidation.valid) {
      saving.fail(intl.formatMessage(systemInvalid.toastTitle), intl.formatMessage(systemInvalid.toastBody));
      focusSection('security', () => document.getElementById('security'));
      return;
    }
    // The Extra QR parameters are stored as one JSON object: typed text that can't be read as one isn't saved.
    if (qrEdited && storedQrParameters(draft.qrParameters) == null) {
      saving.fail(intl.formatMessage(qrInvalid.toastTitle), intl.formatMessage(qrInvalid.toastBody));
      focusSection(
        'enrollment',
        () =>
          document.querySelector<HTMLTextAreaElement>(`[aria-labelledby="${ids}-qrParameters"]`) ??
          document.getElementById('enrollment'),
      );
      return;
    }
    const invalid = host.validate();
    if (invalid) {
      saving.fail(`Fix ${plural(invalid.problems, 'problem')} before saving`, `${invalid.title}: ${invalid.message}`);
      focusSection(invalid.anchor, () => document.getElementById(invalid.anchor));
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
    if (backgroundUploading || reloading) return;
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
      if (draft.policies?.checkInSchedule !== undefined || changed.has('checkInSchedule')) {
        toSave = writeCheckInSchedulePolicy(toSave, checkInScheduleValidation.normalized);
      }
      if (systemSettingsDraft != null || changed.has('system')) {
        toSave = writeSystemSettingsPolicy(toSave, systemSettingsValidation.normalized);
      }
      await saveConfiguration(
        {
          ...toSave,
          name,
          qrParameters,
          extensions: baseline.extensions,
          ...(isNew ? {} : { version: baseline.version }),
        },
        host.changed,
      );
      setConflict(false);
      // A new configuration has no devices yet.
      if (isNew) toast.push('ok', 'Configuration created', name);
      else toast.push('ok', 'Configuration saved', intl.formatMessage(configReachMessages.saved, { name }));
      const watch: ConfigWatch | undefined =
        initial.id != null ? { id: initial.id, until: Date.now() + WATCH_MS } : undefined;
      guard.exit(paths.configurations, watch ? { watch } : undefined);
    } catch (e) {
      if (!isNew && e instanceof ApiError && e.message === 'error.configuration.conflict') {
        // The inline role="alert" callout renders right above StickySaveBar with Reload latest / Dismiss actions;
        // omit a duplicate sticky error toast so it never covers those buttons in the bottom-right corner.
        saving.retry();
        setConflict(true);
        setBusy(false);
        return;
      }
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

  async function reloadLatest() {
    const configId = initial.id;
    if (configId == null || reloading || busy || backgroundUploading) return;
    // The sections, Save and Discard are off meanwhile. What they don't cover (an image picked in a file dialog that
    // was already open) still changes the draft: then the reload gives way, it never drops a change made after the click.
    const changesAtStart = draftChanges.current;
    setReloading(true);
    try {
      // The configuration before its apps: an app change between the two reads then leaves the older version here, and
      // the next save conflicts instead of overwriting it.
      const fresh = await getConfiguration(configId);
      const assigned = await getConfigurationApps(configId);
      if (draftChanges.current !== changesAtStart) {
        toast.push(
          'err',
          intl.formatMessage(conflictMessages.reloadFailedTitle),
          intl.formatMessage(conflictMessages.reloadEdited),
        );
        return;
      }
      const latest: Configuration = { ...fresh, applications: assigned.map((a) => ({ ...a })) };
      setBaseline(latest);
      setAppsError(false);
      setAppsReady(true);
      resetTo(latest);
    } catch (e) {
      toast.push('err', intl.formatMessage(conflictMessages.reloadFailedTitle), apiErrorText(e));
    } finally {
      setReloading(false);
    }
  }

  function resetTo(saved: Configuration) {
    const savedMode = readKioskTitleMode(saved);
    setDraft(saved);
    setKioskTitleMode(savedMode);
    setCustomKioskTitle(savedMode === 'custom' ? (readKioskTitle(saved) ?? '') : '');
    setTitleKept(false);
    setDiscards((n) => n + 1);
    setNameError(null);
    setConflict(false);
    host.reset();
  }

  function discard() {
    if (reloading) return;
    // Back to the loaded values; the leave guard then drops its extra history entry by itself.
    resetTo(baseline);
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
                    selectSection(replaced.section);
                    setKioskShown(true);
                    setPendingJump({ target: replaced, seq: ++jumpSeqRef.current });
                  } else {
                    const needsSwitch = activeSection !== replaced.section;
                    const needsNetworkUnfilter = replaced.section === 'network' && networkFilter !== 'all';
                    const needsSecurityUnfilter = replaced.section === 'security' && securityFilter !== 'all';
                    if (needsSwitch || needsNetworkUnfilter || needsSecurityUnfilter) {
                      flushSync(() => {
                        if (needsSwitch) setSelectedSection(replaced.section);
                        if (needsNetworkUnfilter) setNetworkFilter('all');
                        if (needsSecurityUnfilter) setSecurityFilter('all');
                      });
                      if (needsSwitch) syncUrlHash(replaced.section);
                    }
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
    const triSegment = def.type === 'tri' ? def.segments?.find((s) => s.value === fieldValue) : undefined;
    const isBlockSegment =
      def.type === 'tri' &&
      fieldValue != null &&
      (triSegment ? triSegment.label === 'Block' || triSegment.label === 'Off' : fieldValue === false);
    const triClass =
      def.type === 'tri'
        ? fieldValue == null
          ? 'v2-cfged-tri is-unset'
          : isBlockSegment
            ? 'v2-cfged-tri is-set is-block'
            : 'v2-cfged-tri is-set is-allow'
        : undefined;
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
        className={cx(
          def.type === 'textarea' ? 'v2-cfged-row--wide' : UNDER_LABEL.has(key) ? 'v2-cfged-row--under' : undefined,
          triClass,
        )}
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

  const isFieldConfigured = (key: string): boolean => {
    if (changed.has(key)) return true;
    const def = FIELD[key];
    if (!def) return false;
    const v = readConfigField(draft, def);
    return def.type === 'switch' ? v === true : v != null;
  };

  const filterItems = (items: Item[], onlyConfigured: boolean): Item[] => {
    if (!onlyConfigured) return items;
    const out: Item[] = [];
    let pendingEyebrow: Item | null = null;
    for (const it of items) {
      if (typeof it !== 'string') {
        pendingEyebrow = it;
        continue;
      }
      if (!isFieldConfigured(it)) continue;
      if (pendingEyebrow) {
        out.push(pendingEyebrow);
        pendingEyebrow = null;
      }
      out.push(it);
    }
    return out;
  };

  const renderGroups = (items: Item[], tail?: ReactNode) => {
    const groups: Array<{ key: string; title?: string; fields: string[] }> = [];
    for (const it of items) {
      if (typeof it !== 'string') {
        const title = 'eyebrowMessage' in it ? intl.formatMessage(it.eyebrowMessage) : it.eyebrow;
        const key = 'eyebrowMessage' in it ? String(it.eyebrowMessage.id ?? title) : it.eyebrow;
        groups.push({ key, title, fields: [] });
      } else {
        if (groups.length === 0) groups.push({ key: 'default', fields: [] });
        groups[groups.length - 1].fields.push(it);
      }
    }
    const nonEmpty = groups.filter((g) => g.fields.length > 0);
    if (nonEmpty.length === 0 && tail) {
      return <PolicyGroup>{tail}</PolicyGroup>;
    }
    return nonEmpty.map((g, idx) => (
      <PolicyGroup key={g.key} title={g.title}>
        {g.fields.map((f) => row(f))}
        {idx === nonEmpty.length - 1 ? tail : null}
      </PolicyGroup>
    ));
  };

  const networkScheduleActive = checkInScheduleDraft != null || checkInScheduleInvalid || changed.has('checkInSchedule');
  const networkDnsActive = privateDnsDraft != null || privateDnsInvalid || changed.has('privateDns');
  const networkConfiguredCount =
    LAYOUT.network.filter((it): it is string => typeof it === 'string' && isFieldConfigured(it)).length +
    (networkScheduleActive ? 1 : 0) +
    (networkDnsActive ? 1 : 0);

  const securityPasswordActive = passwordPolicyDraft != null || passwordPolicyInvalid || changed.has('passwordPolicy');
  const securitySystemActive =
    systemSettingsDraft != null || systemSettingsInvalid || changed.has('system') || isFieldConfigured('dateTime');
  const securityConfiguredCount =
    LAYOUT.security.filter((it): it is string => typeof it === 'string' && isFieldConfigured(it)).length +
    (securityPasswordActive ? 1 : 0) +
    (securitySystemActive ? 1 : 0);

  // Kiosk mode off: the kiosk rows fold into one line. Both wrappers move at once, the line closing as the rows open.
  const kioskRows = LAYOUT.kiosk.filter(
    (it) => it !== 'kioskMode' && !(pinOut && it === 'password') && !(titleOut && it === 'kioskTitle'),
  );
  const kioskSwitch = () => document.querySelector<HTMLElement>(`[aria-labelledby="${ids}-kioskMode"]`);
  const kioskBody = (
    <>
      <PolicyGroup>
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
      </PolicyGroup>
      <div
        id={`${ids}-kioskrows`}
        className={`v2-cfged-grow v2-cfged-kx${kioskOpen ? ' is-open' : ''}`}
        inert={!kioskOpen}
      >
        <div className="v2-cfged-grow__in">
          {renderGroups(
            kioskRows,
            <>
              {backgroundImageRow}
              {row('backgroundImageUrl')}
            </>,
          )}
          {gallery}
        </div>
      </div>
    </>
  );

  const section = (id: 'kiosk' | 'network' | 'security' | 'enrollment', title: string) => {
    const sub =
      id === 'network'
        ? intl.formatMessage(editorChromeMessages.networkSubtitle)
        : id === 'security'
          ? intl.formatMessage(editorChromeMessages.securitySubtitle)
          : SECTION_SUB[id];
    const headerActions =
      id === 'network' ? (
        <Segmented<PolicyFilter>
          size="sm"
          aria-label={intl.formatMessage(editorChromeMessages.filterAriaNetwork)}
          value={networkFilter}
          onChange={setNetworkFilter}
          options={[
            { value: 'all', label: intl.formatMessage(editorChromeMessages.filterAll) },
            {
              value: 'configured',
              label: intl.formatMessage(editorChromeMessages.filterConfigured),
              count: networkConfiguredCount,
            },
          ]}
        />
      ) : id === 'security' ? (
        <Segmented<PolicyFilter>
          size="sm"
          aria-label={intl.formatMessage(editorChromeMessages.filterAriaSecurity)}
          value={securityFilter}
          onChange={setSecurityFilter}
          options={[
            { value: 'all', label: intl.formatMessage(editorChromeMessages.filterAll) },
            {
              value: 'configured',
              label: intl.formatMessage(editorChromeMessages.filterConfigured),
              count: securityConfiguredCount,
            },
          ]}
        />
      ) : undefined;
    const networkOnlyConfigured = networkFilter === 'configured';
    const securityOnlyConfigured = securityFilter === 'configured';
    const networkItems = id === 'network' ? filterItems(LAYOUT.network, networkOnlyConfigured) : [];
    const securityItems = id === 'security' ? filterItems(LAYOUT.security, securityOnlyConfigured) : [];
    const showNetworkSchedule = !networkOnlyConfigured || networkScheduleActive;
    const showNetworkDns = !networkOnlyConfigured || networkDnsActive;
    const showSecurityPassword = !securityOnlyConfigured || securityPasswordActive;
    const showSecuritySystem = !securityOnlyConfigured || securitySystemActive;
    const networkEmpty = networkOnlyConfigured && networkItems.length === 0 && !showNetworkSchedule && !showNetworkDns;
    const securityEmpty =
      securityOnlyConfigured && securityItems.length === 0 && !showSecurityPassword && !showSecuritySystem;

    return (
      <section id={id} aria-labelledby={`${ids}-${id}-h`} className="v2-cfged-section">
        <div className="v2-cfged-sec-head">
          <div className="v2-cfged-sec-head__text">
            <h2 id={`${ids}-${id}-h`} className="v2-cfged-sec-head__title">
              {title}
            </h2>
            {sub ? <p className="v2-cfged-sec-head__sub">{sub}</p> : null}
          </div>
          {headerActions ? <div className="v2-cfged-sec-head__actions">{headerActions}</div> : null}
        </div>
        {id === 'kiosk' ? (
          kioskBody
        ) : id === 'network' ? (
          <>
            {networkEmpty ? (
              <Card as="div" className="v2-cfged-filter-empty">
                <p>{intl.formatMessage(editorChromeMessages.filterEmptyNetwork)}</p>
                <Button size="sm" onClick={() => setNetworkFilter('all')}>
                  {intl.formatMessage(editorChromeMessages.filterShowAll)}
                </Button>
              </Card>
            ) : (
              <>
                {renderGroups(networkItems)}
                {showNetworkSchedule ? (
                  <ConnectivityScheduleControls
                    idPrefix={ids}
                    value={checkInScheduleDraft}
                    rawValue={draft.policies?.checkInSchedule}
                    changed={changed.has('checkInSchedule')}
                    readOnly={readOnly}
                    isNew={isNew}
                    enrolledCount={deviceCount}
                    onChange={(next) => setDraft((d) => writeCheckInSchedulePolicy(d, next))}
                  />
                ) : null}
                {showNetworkDns ? (
                  <PrivateDnsControls
                    idPrefix={ids}
                    value={privateDnsDraft}
                    rawValue={draft.policies?.privateDns}
                    changed={changed.has('privateDns')}
                    readOnly={readOnly}
                    onChange={(next) => setDraft((d) => writePrivateDnsPolicy(d, next))}
                  />
                ) : null}
              </>
            )}
            {GROUP_NOTES.Network ? (
              <Disclosure
                className="v2-cfged-section__note"
                summary={intl.formatMessage(editorChromeMessages.notManagedSummary)}
              >
                <p>{GROUP_NOTES.Network}</p>
              </Disclosure>
            ) : null}
          </>
        ) : id === 'security' ? (
          <>
            {securityEmpty ? (
              <Card as="div" className="v2-cfged-filter-empty">
                <p>{intl.formatMessage(editorChromeMessages.filterEmptySecurity)}</p>
                <Button size="sm" onClick={() => setSecurityFilter('all')}>
                  {intl.formatMessage(editorChromeMessages.filterShowAll)}
                </Button>
              </Card>
            ) : (
              <>
                {renderGroups(securityItems)}
                {showSecurityPassword ? (
                  <PasswordPolicyControls
                    idPrefix={ids}
                    value={passwordPolicyDraft}
                    rawValue={draft.policies?.passwordPolicy}
                    changed={changed.has('passwordPolicy')}
                    keyguardConflict={passwordKeyguardConflict}
                    readOnly={readOnly}
                    resetKey={discards}
                    onChange={(next) => setDraft((d) => writePasswordPolicy(d, next))}
                  />
                ) : null}
                {showSecuritySystem ? (
                  <SystemSettingsControls
                    value={systemSettingsDraft}
                    baseline={systemSettingsBaseline}
                    readOnly={readOnly}
                    dateTimeRow={row('dateTime')}
                    onChange={(next) => setDraft((d) => writeSystemSettingsPolicy(d, next))}
                  />
                ) : null}
              </>
            )}
            {GROUP_NOTES.Restrictions ? (
              <Disclosure
                className="v2-cfged-section__note"
                summary={intl.formatMessage(editorChromeMessages.notManagedSummary)}
              >
                <p>{GROUP_NOTES.Restrictions}</p>
              </Disclosure>
            ) : null}
          </>
        ) : (
          renderGroups(LAYOUT[id])
        )}
      </section>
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
  else if (!isNew && changed.has('checkInSchedule') && deviceCount != null && deviceCount > 0)
    message = intl.formatMessage(scheduleInvalidMsg.saveBarEnrolledCount, { count: deviceCount });
  else if (!isNew && changed.has('checkInSchedule') && deviceCount == null)
    message = intl.formatMessage(scheduleInvalidMsg.saveBarEnrolledUnknown);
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

  // ---- sections ----
  // Core's cards, which its contributions render among the extensions' sections (ext/core/config.tsx).
  const coreParts: Record<CoreConfigSection, ReactNode> = {
    identity: (
      <section id="identity" aria-labelledby={`${ids}-identity-h`} className="v2-cfged-section">
        <div className="v2-cfged-sec-head">
          <div className="v2-cfged-sec-head__text">
            <h2 id={`${ids}-identity-h`} className="v2-cfged-sec-head__title">
              Identity
            </h2>
          </div>
        </div>
        <PolicyGroup padding="default">
          <div className="v2-cfged-identity">
            <Field
              label={
                <span className="v2-cfged-labelline">
                  {FIELD.name.label}
                  {changed.has('name') && !readOnly ? <ChangedChip /> : null}
                </span>
              }
              error={nameError}
            >
              <Input
                ref={nameRef}
                value={draft.name == null ? '' : String(draft.name)}
                disabled={readOnly}
                required
                onChange={(e) => {
                  set('name', e.target.value);
                  if (nameError) setNameError(null);
                }}
              />
            </Field>
            <Field
              label={
                <span className="v2-cfged-labelline">
                  {FIELD.description.label}
                  {changed.has('description') && !readOnly ? <ChangedChip /> : null}
                </span>
              }
            >
              <Textarea
                rows={2}
                value={draft.description == null ? '' : String(draft.description)}
                disabled={readOnly}
                onChange={(e) =>
                  set('description', e.target.value === '' && baseline.description == null ? baseline.description : e.target.value)
                }
              />
            </Field>
          </div>
        </PolicyGroup>

        <PolicyGroup
          padding="default"
          title={intl.formatMessage(organizationMessages.eyebrow)}
          titleAdornment={<AgentTag version="0.7.0" />}
          subtitle={intl.formatMessage(organizationMessages.subtitle)}
        >
          <div className="v2-cfged-org">
            {(() => {
              const nameErrorMsg = orgFieldError('name', organizationValidation.fields.name);
              const nameId = `${ids}-org-name`;
              const nameHelpId = `${nameId}-help`;
              const nameErrId = nameErrorMsg ? `${nameId}-err` : undefined;
              return (
                <div className="v2-field">
                  <div className="v2-cfged-labelline">
                    <label className="v2-field__label" htmlFor={nameId}>
                      {intl.formatMessage(organizationMessages.nameLabel)}
                    </label>
                    <MinApiTag api={26} />
                    {organizationFieldChanged(baseline, draft, 'name') && !readOnly ? <ChangedChip /> : null}
                  </div>
                  <Input
                    id={nameId}
                    aria-describedby={[nameHelpId, nameErrId].filter(Boolean).join(' ')}
                    aria-invalid={nameErrorMsg ? true : undefined}
                    tone={nameErrorMsg ? 'invalid' : undefined}
                    value={organizationDraft?.name ?? ''}
                    disabled={readOnly}
                    onChange={(e) => setDraft((d) => writeOrganizationField(d, 'name', e.target.value))}
                  />
                  <span id={nameHelpId} className="v2-field__help">
                    {intl.formatMessage(organizationMessages.nameHelp)}
                  </span>
                  {nameErrorMsg ? (
                    <span id={nameErrId} className="v2-field__error">
                      {nameErrorMsg}
                    </span>
                  ) : null}
                </div>
              );
            })()}
            <Field
              label={
                <span className="v2-cfged-labelline">
                  {intl.formatMessage(organizationMessages.lockScreenLabel)}
                  {organizationFieldChanged(baseline, draft, 'lockScreenInfo') && !readOnly ? <ChangedChip /> : null}
                </span>
              }
              help={intl.formatMessage(organizationMessages.lockScreenHelp)}
              error={orgFieldError('lockScreenInfo', organizationValidation.fields.lockScreenInfo)}
            >
              <Textarea
                rows={2}
                value={organizationDraft?.lockScreenInfo ?? ''}
                disabled={readOnly}
                onChange={(e) => setDraft((d) => writeOrganizationField(d, 'lockScreenInfo', e.target.value))}
              />
            </Field>
            <Field
              label={
                <span className="v2-cfged-labelline">
                  {intl.formatMessage(organizationMessages.shortSupportLabel)}
                  {organizationFieldChanged(baseline, draft, 'shortSupportMessage') && !readOnly ? <ChangedChip /> : null}
                </span>
              }
              help={intl.formatMessage(organizationMessages.shortSupportHelp)}
              error={orgFieldError('shortSupportMessage', organizationValidation.fields.shortSupportMessage)}
            >
              <Textarea
                rows={2}
                value={organizationDraft?.shortSupportMessage ?? ''}
                disabled={readOnly}
                onChange={(e) => setDraft((d) => writeOrganizationField(d, 'shortSupportMessage', e.target.value))}
              />
            </Field>
            <Field
              label={
                <span className="v2-cfged-labelline">
                  {intl.formatMessage(organizationMessages.longSupportLabel)}
                  {organizationFieldChanged(baseline, draft, 'longSupportMessage') && !readOnly ? <ChangedChip /> : null}
                </span>
              }
              help={intl.formatMessage(organizationMessages.longSupportHelp)}
              error={orgFieldError('longSupportMessage', organizationValidation.fields.longSupportMessage)}
            >
              <Textarea
                rows={2}
                value={organizationDraft?.longSupportMessage ?? ''}
                disabled={readOnly}
                onChange={(e) => setDraft((d) => writeOrganizationField(d, 'longSupportMessage', e.target.value))}
              />
            </Field>
          </div>
        </PolicyGroup>
      </section>
    ),
    apps: (
      <section id="apps" aria-labelledby={`${ids}-apps-h`} className="v2-cfged-section">
        <div className="v2-cfged-sec-head">
          <div className="v2-cfged-sec-head__text">
            <h2 id={`${ids}-apps-h`} className="v2-cfged-sec-head__title">
              Apps
            </h2>
            <p className="v2-cfged-sec-head__sub">What gets installed, and which apps the kiosk shows.</p>
          </div>
          {readOnly ? null : (
            <div className="v2-cfged-sec-head__actions">
              <Button size="sm" icon={<IconPlus />} onClick={() => setPickerOpen(true)} disabled={!appsReady || !libraryReady}>
                Add apps
              </Button>
            </div>
          )}
        </div>
        {library === 'error' ? (
          <div className="v2-cfged-libnote">
            <ErrorState thing="the app library" detail="Apps can’t be added until it loads." onRetry={onRetryLibrary} />
          </div>
        ) : null}
        <PolicyGroup title={intl.formatMessage(editorChromeMessages.appsDeliveryGroup)}>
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
        </PolicyGroup>
        <PolicyGroup title={intl.formatMessage(editorChromeMessages.appsAssignedGroup)}>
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
        </PolicyGroup>
        <Disclosure className="v2-cfged-section__note" summary="What On devices does">
          <p>{intl.formatMessage(kioskOn ? legacyCardMessages.appsRemoveNoteKiosk : legacyCardMessages.appsRemoveNote)}</p>
        </Disclosure>
      </section>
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
                <div className="v2-cfged-eyebrow">
                  <Eyebrow as="h3">{group}</Eyebrow>
                </div>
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

      <div className="v2-cfged-shell">
        <SectionTabs items={host.nav} idBase={ids} active={activeSection} onSelect={selectSection} />
        <div className="v2-cfged-stage">
          <div className="v2-cfged-sections" inert={reloading}>
            <CoreConfigProvider parts={coreParts}>{host.sections}</CoreConfigProvider>
          </div>

          {conflict && !readOnly ? (
            <Callout tone="alert" role="alert" icon={<IconWarning size={16} />} className="v2-cfged-conflict">
              <div className="v2-cfged-conflict__body">
                <p className="v2-cfged-conflict__text">{intl.formatMessage(conflictMessages.body)}</p>
                <div className="v2-cfged-conflict__actions">
                  <Button
                    size="sm"
                    variant="primary"
                    onClick={() => void reloadLatest()}
                    disabled={busy || backgroundUploading}
                    disabledReason={saveBlocked}
                    pending={reloading}
                    pendingLabel={intl.formatMessage(conflictMessages.reloading)}
                  >
                    {intl.formatMessage(conflictMessages.reload)}
                  </Button>
                  <Button size="sm" onClick={() => setConflict(false)} disabled={reloading}>
                    {intl.formatMessage(conflictMessages.dismiss)}
                  </Button>
                </div>
              </div>
            </Callout>
          ) : null}

          {readOnly ? null : (
            <StickySaveBar
              count={count}
              message={message}
              onDiscard={discard}
              onSave={requestSave}
              saveLabel={isNew ? 'Create configuration' : 'Save and apply'}
              busy={busy || reloading}
              busyLabel={reloading ? intl.formatMessage(conflictMessages.reloading) : isNew ? 'Creating' : 'Saving'}
              saveDisabled={!appsReady || backgroundUploading}
              saveDisabledReason={saveBlocked}
            />
          )}
        </div>
      </div>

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
