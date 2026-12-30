import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { defineMessages, FormattedMessage, useIntl, type NoMessageValues } from 'react-intl';
import { useNavigate } from 'react-router';
import { appCategory, listApplications, type Application } from '../api/applications';
import { listConfigurations, type ConfigurationSummary } from '../api/configurations';
import { searchDevices, type DeviceView } from '../api/devices';
import { presenceOf } from '../data/fleetHealth';
import { getSwr, setSwr } from '../data/swrCache';
import { CORE_PAGE_ACCESS } from '../ext/core/access';
import { useCurrentUser, usePermission } from '../ext/permissions';
import { paths } from '../routes';
import { cx } from './cx';
import {
  IconApps,
  IconConfigurations,
  IconDevices,
  IconEnroll,
  IconEnter,
  IconMoon,
  IconOverview,
  IconSearch,
  IconSettings,
  IconSun,
  IconUsers,
} from './icons';
import { RelativeTime } from './RelativeTime';
import { STATUS_META } from './Status';
import { useTheme } from './theme';
import { useExit } from './useExit';
import './CommandPalette.css';

type PaletteGroup = 'devices' | 'configurations' | 'apps' | 'navigate' | 'quickActions';

const paletteMessages = defineMessages<
  Record<
    | 'triggerText'
    | 'dialogLabel'
    | 'searchPlaceholder'
    | 'searchLabel'
    | 'syncing'
    | 'resultsLabel'
    | 'hintMove'
    | 'hintOpen'
    | 'groupDevices'
    | 'groupConfigurations'
    | 'groupApps'
    | 'groupNavigate'
    | 'groupQuickActions'
    | 'configurationFallback'
    | 'applicationFallback'
    | 'kioskPill'
    | 'appCatUploaded'
    | 'appCatSystem'
    | 'appCatWeb'
    | 'navOverview'
    | 'navOverviewMeta'
    | 'navDevices'
    | 'navConfigurations'
    | 'navApps'
    | 'navAppsMeta'
    | 'navEnroll'
    | 'navEnrollMeta'
    | 'navUsers'
    | 'navUsersMeta'
    | 'navSettings'
    | 'navSettingsMeta'
    | 'actLightTheme'
    | 'actDarkTheme'
    | 'actThemeMeta'
    | 'actOffline'
    | 'actOfflineMeta'
    | 'actOutsideSchedule'
    | 'actOutsideScheduleMeta'
    | 'actAttention'
    | 'actAttentionMeta',
    NoMessageValues
  > & {
    empty: { query: string };
    footerSummary: { devices: number; configs: number };
    androidVersion: { version: string };
    agentVersion: { version: string };
    configDeviceCounts: { total: number; online: number };
    appVersion: { version: string };
    navDevicesMeta: { count: number };
    navConfigurationsMeta: { count: number };
  }
>({
  triggerText: { id: 'ui.commandPalette.triggerText', defaultMessage: 'Search' },
  dialogLabel: { id: 'ui.commandPalette.dialogLabel', defaultMessage: 'MDMesh command palette' },
  searchPlaceholder: {
    id: 'ui.commandPalette.searchPlaceholder',
    defaultMessage: 'Search devices, configurations, apps, or actions',
  },
  searchLabel: { id: 'ui.commandPalette.searchLabel', defaultMessage: 'Search fleet and commands' },
  syncing: { id: 'ui.commandPalette.syncing', defaultMessage: 'Syncing' },
  resultsLabel: { id: 'ui.commandPalette.resultsLabel', defaultMessage: 'Results' },
  empty: { id: 'ui.commandPalette.empty', defaultMessage: 'No fleet matches for “{query}”' },
  hintMove: { id: 'ui.commandPalette.hintMove', defaultMessage: 'Move' },
  hintOpen: { id: 'ui.commandPalette.hintOpen', defaultMessage: 'Open' },
  footerSummary: {
    id: 'ui.commandPalette.footerSummary',
    defaultMessage: '{devices, plural, one {# device} other {# devices}} · {configs, plural, one {# config} other {# configs}}',
  },
  groupDevices: { id: 'ui.commandPalette.group.devices', defaultMessage: 'Devices' },
  groupConfigurations: { id: 'ui.commandPalette.group.configurations', defaultMessage: 'Configurations' },
  groupApps: { id: 'ui.commandPalette.group.apps', defaultMessage: 'Apps' },
  groupNavigate: { id: 'ui.commandPalette.group.navigate', defaultMessage: 'Navigate' },
  groupQuickActions: { id: 'ui.commandPalette.group.quickActions', defaultMessage: 'Quick actions' },
  androidVersion: { id: 'ui.commandPalette.device.androidVersion', defaultMessage: 'Android {version}' },
  agentVersion: { id: 'ui.commandPalette.device.agentVersion', defaultMessage: 'Agent {version}' },
  kioskPill: { id: 'ui.commandPalette.kiosk', defaultMessage: 'Kiosk' },
  configDeviceCounts: {
    id: 'ui.commandPalette.config.deviceCounts',
    defaultMessage: '{total, plural, one {# device} other {# devices}} · {online} online',
  },
  appVersion: { id: 'ui.commandPalette.app.version', defaultMessage: 'v{version}' },
  appCatUploaded: { id: 'ui.commandPalette.app.uploaded', defaultMessage: 'Uploaded' },
  appCatSystem: { id: 'ui.commandPalette.app.system', defaultMessage: 'System' },
  appCatWeb: { id: 'ui.commandPalette.app.web', defaultMessage: 'Web' },
  configurationFallback: { id: 'ui.commandPalette.config.fallback', defaultMessage: 'Configuration' },
  applicationFallback: { id: 'ui.commandPalette.app.fallback', defaultMessage: 'Application' },
  navOverview: { id: 'ui.commandPalette.nav.overview', defaultMessage: 'Overview' },
  navOverviewMeta: { id: 'ui.commandPalette.nav.overviewMeta', defaultMessage: 'Fleet health & recent activity' },
  navDevices: { id: 'ui.commandPalette.nav.devices', defaultMessage: 'Devices' },
  navDevicesMeta: { id: 'ui.commandPalette.nav.devicesMeta', defaultMessage: '{count} enrolled' },
  navConfigurations: { id: 'ui.commandPalette.nav.configurations', defaultMessage: 'Configurations' },
  navConfigurationsMeta: {
    id: 'ui.commandPalette.nav.configurationsMeta',
    defaultMessage: '{count, plural, one {# policy} other {# policies}}',
  },
  navApps: { id: 'ui.commandPalette.nav.apps', defaultMessage: 'Apps' },
  navAppsMeta: { id: 'ui.commandPalette.nav.appsMeta', defaultMessage: 'Custom APKs & F-Droid library' },
  navEnroll: { id: 'ui.commandPalette.nav.enroll', defaultMessage: 'Enroll device' },
  navEnrollMeta: { id: 'ui.commandPalette.nav.enrollMeta', defaultMessage: 'Generate provisioning QR or token' },
  navUsers: { id: 'ui.commandPalette.nav.users', defaultMessage: 'Users' },
  navUsersMeta: { id: 'ui.commandPalette.nav.usersMeta', defaultMessage: 'Roles & operator access' },
  navSettings: { id: 'ui.commandPalette.nav.settings', defaultMessage: 'Settings' },
  navSettingsMeta: { id: 'ui.commandPalette.nav.settingsMeta', defaultMessage: 'Server defaults, rollout & updates' },
  actLightTheme: { id: 'ui.commandPalette.act.lightTheme', defaultMessage: 'Switch to Light theme' },
  actDarkTheme: { id: 'ui.commandPalette.act.darkTheme', defaultMessage: 'Switch to Dark theme' },
  actThemeMeta: { id: 'ui.commandPalette.act.themeMeta', defaultMessage: 'Toggle console appearance' },
  actOffline: { id: 'ui.commandPalette.act.offline', defaultMessage: 'View offline devices' },
  actOfflineMeta: { id: 'ui.commandPalette.act.offlineMeta', defaultMessage: 'Filter Devices list by offline status' },
  actOutsideSchedule: { id: 'ui.commandPalette.act.outsideSchedule', defaultMessage: 'View devices outside schedule' },
  actOutsideScheduleMeta: {
    id: 'ui.commandPalette.act.outsideScheduleMeta',
    defaultMessage: 'Filter Devices list by quiet hours',
  },
  actAttention: { id: 'ui.commandPalette.act.attention', defaultMessage: 'View devices needing attention' },
  actAttentionMeta: {
    id: 'ui.commandPalette.act.attentionMeta',
    defaultMessage: 'Filter Devices list by configuration issues',
  },
});

const GROUP_MESSAGE = {
  devices: paletteMessages.groupDevices,
  configurations: paletteMessages.groupConfigurations,
  apps: paletteMessages.groupApps,
  navigate: paletteMessages.groupNavigate,
  quickActions: paletteMessages.groupQuickActions,
} as const;

interface PaletteContextValue {
  open: boolean;
  openPalette: () => void;
  closePalette: () => void;
}

const PaletteContext = createContext<PaletteContextValue>({
  open: false,
  openPalette: () => {},
  closePalette: () => {},
});

export function useCommandPalette(): PaletteContextValue {
  return useContext(PaletteContext);
}

interface PaletteCache {
  devices: DeviceView[];
  totalDevices: number;
  configs: ConfigurationSummary[];
  apps: Application[];
}

const PALETTE_CACHE_KEY = 'commandPalette:data';
const CACHE_TTL_MS = 20_000;

interface PaletteItem {
  id: string;
  group: PaletteGroup;
  label: string;
  subCode?: string;
  pill?: string;
  meta?: string;
  metaMono?: boolean;
  recency?: number;
  mono?: boolean;
  tone?: 'online' | 'outsideSchedule' | 'offline' | 'wiped';
  statusLabel?: string;
  icon?: ReactNode;
  keywords: string;
  run: () => void;
}

function isEditableTarget(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  if (target.isContentEditable) return true;
  const tag = target.tagName;
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT';
}

function scoreMatch(item: PaletteItem, q: string): number {
  if (!q) return 1;
  const hay = `${item.label} ${item.subCode ?? ''} ${item.meta ?? ''} ${item.keywords}`.toLowerCase();
  const label = item.label.toLowerCase();
  if (label === q || item.subCode?.toLowerCase() === q) return 100;
  if (label.startsWith(q) || item.subCode?.toLowerCase().startsWith(q)) return 80;
  if (hay.includes(q)) return 50;
  // Subsequence fuzzy fallback for quick ID typing (e.g. "wh04" -> "WH-SCAN-04")
  let qi = 0;
  for (let i = 0; i < hay.length && qi < q.length; i++) {
    if (hay[i] === q[qi]) qi++;
  }
  return qi === q.length ? 20 : 0;
}

/**
 * MDMesh Command Deck (⌘K / Ctrl+K): instant jump to any device, configuration, app, page, or fleet action.
 * Mounted once in AppShell so both the sidebar's MDMesh Command Deck bar and global keyboard shortcuts open it.
 */
export function CommandPaletteProvider({ children }: { children: ReactNode }) {
  const [open, setOpen] = useState(false);
  const openPalette = useCallback(() => setOpen(true), []);
  const closePalette = useCallback(() => setOpen(false), []);
  const { mounted, leaving, onAnimationEnd } = useExit(open);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        setOpen((v) => !v);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const value = useMemo(() => ({ open, openPalette, closePalette }), [open, openPalette, closePalette]);

  return (
    <PaletteContext.Provider value={value}>
      {children}
      {mounted ? <CommandPaletteDialog leaving={leaving} onAnimationEnd={onAnimationEnd} onClose={closePalette} /> : null}
    </PaletteContext.Provider>
  );
}

/**
 * Quiet sidebar command shortcut fixture: matches the sidebar's rhythm and invites ⌘K / Ctrl+K search
 * without pretending to be a separate inline input.
 */
export function CommandDeckTrigger({ onOpen, compact = false }: { onOpen?: () => void; compact?: boolean }) {
  const intl = useIntl();
  const { openPalette } = useCommandPalette();
  const isMac = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/i.test(navigator.platform || navigator.userAgent);
  const activate = () => {
    onOpen?.();
    openPalette();
  };
  return (
    <button
      type="button"
      className={cx('v2-decktrigger', compact && 'v2-decktrigger--compact')}
      onClick={activate}
      aria-keyshortcuts="Meta+K Control+K"
    >
      <span className="v2-decktrigger__icon" aria-hidden="true">
        <IconSearch size={15} />
      </span>
      <span className="v2-decktrigger__label">{intl.formatMessage(paletteMessages.triggerText)}</span>
      <span className="v2-decktrigger__keys" aria-hidden="true">
        <kbd className="v2-kbd">{isMac ? '⌘K' : 'Ctrl K'}</kbd>
      </span>
    </button>
  );
}

const FOCUSABLE_SELECTOR =
  'input:not([disabled]), button:not([disabled]), a[href], select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

function CommandPaletteDialog({
  leaving,
  onAnimationEnd,
  onClose,
}: {
  leaving: boolean;
  onAnimationEnd: (e: React.AnimationEvent) => void;
  onClose: () => void;
}) {
  const intl = useIntl();
  const navigate = useNavigate();
  const { theme, setPreference } = useTheme();
  const user = useCurrentUser();
  const canConfigurations = usePermission(CORE_PAGE_ACCESS.configurations);
  const canApps = usePermission(CORE_PAGE_ACCESS.apps);
  const canEnroll = usePermission(CORE_PAGE_ACCESS.enroll);
  const canUsers = usePermission(CORE_PAGE_ACCESS.users);
  const userScope = user ? `${user.id}:${user.login}` : 'anon';
  const cacheKey = `${PALETTE_CACHE_KEY}:${userScope}:${Number(canConfigurations)}:${Number(canApps)}`;
  const initialCache = getSwr<PaletteCache>(cacheKey, CACHE_TTL_MS);
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const [loading, setLoading] = useState(!initialCache);
  const [devices, setDevices] = useState<DeviceView[]>(initialCache?.devices ?? []);
  const [totalDevices, setTotalDevices] = useState<number>(initialCache?.totalDevices ?? 0);
  const [configs, setConfigs] = useState<ConfigurationSummary[]>(canConfigurations ? (initialCache?.configs ?? []) : []);
  const [apps, setApps] = useState<Application[]>(canApps ? (initialCache?.apps ?? []) : []);
  const dialogRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const listRef = useRef<HTMLDivElement>(null);
  const returnFocus = useRef<HTMLElement | null>(null);

  useEffect(() => {
    returnFocus.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    inputRef.current?.focus();
    return () => {
      if (returnFocus.current && document.contains(returnFocus.current)) {
        returnFocus.current.focus();
      }
    };
  }, []);

  useEffect(() => {
    if (leaving) return;
    const onWindowKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !e.defaultPrevented) {
        e.preventDefault();
        onClose();
        return;
      }
      if (e.key !== 'Tab') return;
      const root = dialogRef.current;
      if (!root) return;
      const focusables = Array.from(root.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR));
      if (focusables.length === 0) {
        e.preventDefault();
        return;
      }
      const first = focusables[0];
      const last = focusables[focusables.length - 1];
      const current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      if (!current || !root.contains(current)) {
        e.preventDefault();
        (e.shiftKey ? last : first).focus();
      } else if (e.shiftKey && current === first) {
        e.preventDefault();
        last.focus();
      } else if (!e.shiftKey && current === last) {
        e.preventDefault();
        first.focus();
      }
    };
    window.addEventListener('keydown', onWindowKey);
    return () => window.removeEventListener('keydown', onWindowKey);
  }, [leaving, onClose]);

  useEffect(() => {
    const cached = getSwr<PaletteCache>(cacheKey, CACHE_TTL_MS);
    if (cached) {
      setDevices(cached.devices);
      setTotalDevices(cached.totalDevices);
      setConfigs(canConfigurations ? cached.configs : []);
      setApps(canApps ? cached.apps : []);
      setLoading(false);
      return;
    }
    let cancelled = false;
    setLoading(true);
    void Promise.allSettled([
      searchDevices({ pageSize: 100, pageNum: 1 }),
      canConfigurations ? listConfigurations() : Promise.resolve<ConfigurationSummary[]>([]),
      canApps ? listApplications() : Promise.resolve<Application[]>([]),
    ]).then(([devRes, cfgRes, appRes]) => {
      if (cancelled) return;
      const nextDevices = devRes.status === 'fulfilled' ? devRes.value.devices.items : [];
      const nextTotalDevices =
        devRes.status === 'fulfilled' ? (devRes.value.devices.totalItemsCount ?? nextDevices.length) : 0;
      const nextConfigs = canConfigurations && cfgRes.status === 'fulfilled' ? cfgRes.value : [];
      const nextApps = canApps && appRes.status === 'fulfilled' ? appRes.value : [];
      setSwr<PaletteCache>(cacheKey, {
        devices: nextDevices,
        totalDevices: nextTotalDevices,
        configs: nextConfigs,
        apps: nextApps,
      });
      setDevices(nextDevices);
      setTotalDevices(nextTotalDevices);
      setConfigs(nextConfigs);
      setApps(nextApps);
      setLoading(false);
    });
    return () => {
      cancelled = true;
    };
  }, [cacheKey, canConfigurations, canApps]);

  const configMap = useMemo(() => {
    const map = new Map<number, string>();
    for (const c of configs) map.set(c.id, c.name);
    return map;
  }, [configs]);

  const configDeviceStats = useMemo(() => {
    const now = Date.now();
    const map = new Map<number, { total: number; online: number }>();
    for (const d of devices) {
      if (d.configurationId == null) continue;
      const cur = map.get(d.configurationId) ?? { total: 0, online: 0 };
      cur.total += 1;
      if (presenceOf(d.lastUpdate, false, now, d.wipedAt, d) === 'online') cur.online += 1;
      map.set(d.configurationId, cur);
    }
    return map;
  }, [devices]);

  const allItems = useMemo<PaletteItem[]>(() => {
    const now = Date.now();
    const go = (to: string) => () => {
      onClose();
      navigate(to);
    };
    const items: PaletteItem[] = [];
    const kioskLabel = intl.formatMessage(paletteMessages.kioskPill);

    for (const d of devices) {
      const cfgName = d.configurationId != null ? configMap.get(d.configurationId) : undefined;
      const presence = presenceOf(d.lastUpdate, false, now, d.wipedAt, d);
      const tone: PaletteItem['tone'] =
        presence === 'wiped'
          ? 'wiped'
          : presence === 'outsideSchedule'
            ? 'outsideSchedule'
            : presence === 'online'
              ? 'online'
              : 'offline';
      const named = Boolean(d.description?.trim());
      const metaParts = [
        cfgName,
        d.androidVersion ? intl.formatMessage(paletteMessages.androidVersion, { version: d.androidVersion }) : null,
        d.agentVersion ? intl.formatMessage(paletteMessages.agentVersion, { version: d.agentVersion }) : null,
      ].filter(Boolean);
      const statusMeta = STATUS_META[presence];
      const statusLabel = statusMeta.message ? intl.formatMessage(statusMeta.message) : statusMeta.label;
      items.push({
        id: `dev:${d.id}`,
        group: 'devices',
        label: named ? d.description!.trim() : d.number,
        subCode: named ? d.number : undefined,
        pill: d.kioskMode ? kioskLabel : undefined,
        meta: metaParts.join(' · ') || undefined,
        recency: tone === 'offline' && d.lastUpdate ? d.lastUpdate : undefined,
        mono: !named,
        tone,
        statusLabel,
        keywords: `${d.number} ${d.description ?? ''} ${d.serial ?? ''} ${d.imei ?? ''} ${d.publicIp ?? ''} ${d.agentVersion ?? ''} ${d.kioskMode ? 'kiosk' : ''} ${cfgName ?? ''} ${statusLabel} device`,
        run: go(paths.device(d.number)),
      });
    }

    const allDevicesLoaded = totalDevices <= devices.length;
    if (canConfigurations) {
      for (const c of configs) {
        const stats = allDevicesLoaded ? configDeviceStats.get(c.id) : undefined;
        const countLabel =
          stats && stats.total > 0
            ? intl.formatMessage(paletteMessages.configDeviceCounts, { total: stats.total, online: stats.online })
            : null;
        const metaParts = [countLabel, c.description].filter(Boolean);
        items.push({
          id: `cfg:${c.id}`,
          group: 'configurations',
          label: c.name,
          pill: c.kioskMode ? kioskLabel : undefined,
          meta: metaParts.join(' · ') || intl.formatMessage(paletteMessages.configurationFallback),
          icon: <IconConfigurations size={15} />,
          keywords: `${c.name} ${c.description ?? ''} ${c.kioskMode ? 'kiosk' : ''} config policy`,
          run: go(paths.configuration(c.id)),
        });
      }
    }

    if (canApps) {
      const catLabels = {
        uploaded: intl.formatMessage(paletteMessages.appCatUploaded),
        system: intl.formatMessage(paletteMessages.appCatSystem),
        web: intl.formatMessage(paletteMessages.appCatWeb),
      };
      for (const a of apps) {
        const cat = appCategory(a);
        const catLabel = catLabels[cat];
        const metaParts = [
          a.pkg,
          a.version ? intl.formatMessage(paletteMessages.appVersion, { version: a.version }) : null,
          catLabel,
        ].filter(Boolean);
        items.push({
          id: `app:${a.id ?? a.pkg}`,
          group: 'apps',
          label: a.name || a.pkg || intl.formatMessage(paletteMessages.applicationFallback),
          meta: metaParts.join(' · ') || undefined,
          metaMono: true,
          icon: <IconApps size={15} />,
          keywords: `${a.name ?? ''} ${a.pkg ?? ''} ${a.version ?? ''} ${catLabel} apk app`,
          run: go(paths.apps),
        });
      }
    }

    items.push(
      {
        id: 'nav:overview',
        group: 'navigate',
        label: intl.formatMessage(paletteMessages.navOverview),
        meta: intl.formatMessage(paletteMessages.navOverviewMeta),
        icon: <IconOverview size={15} />,
        keywords: 'home dashboard overview fleet health',
        run: go(paths.overview),
      },
      {
        id: 'nav:devices',
        group: 'navigate',
        label: intl.formatMessage(paletteMessages.navDevices),
        meta: intl.formatMessage(paletteMessages.navDevicesMeta, { count: totalDevices }),
        icon: <IconDevices size={15} />,
        keywords: 'devices phones tablets fleet list',
        run: go(paths.devices),
      },
    );
    if (canConfigurations) {
      items.push({
        id: 'nav:configurations',
        group: 'navigate',
        label: intl.formatMessage(paletteMessages.navConfigurations),
        meta: intl.formatMessage(paletteMessages.navConfigurationsMeta, { count: configs.length }),
        icon: <IconConfigurations size={15} />,
        keywords: 'configurations profiles kiosk policies',
        run: go(paths.configurations),
      });
    }
    if (canApps) {
      items.push({
        id: 'nav:apps',
        group: 'navigate',
        label: intl.formatMessage(paletteMessages.navApps),
        meta: intl.formatMessage(paletteMessages.navAppsMeta),
        icon: <IconApps size={15} />,
        keywords: 'apps apk library fdroid',
        run: go(paths.apps),
      });
    }
    if (canEnroll) {
      items.push({
        id: 'nav:enroll',
        group: 'navigate',
        label: intl.formatMessage(paletteMessages.navEnroll),
        meta: intl.formatMessage(paletteMessages.navEnrollMeta),
        icon: <IconEnroll size={15} />,
        keywords: 'enroll qr code provision setup add device',
        run: go(paths.enroll),
      });
    }
    if (canUsers) {
      items.push({
        id: 'nav:users',
        group: 'navigate',
        label: intl.formatMessage(paletteMessages.navUsers),
        meta: intl.formatMessage(paletteMessages.navUsersMeta),
        icon: <IconUsers size={15} />,
        keywords: 'users admins roles accounts',
        run: go(paths.users),
      });
    }
    items.push({
      id: 'nav:settings',
      group: 'navigate',
      label: intl.formatMessage(paletteMessages.navSettings),
      meta: intl.formatMessage(paletteMessages.navSettingsMeta),
      icon: <IconSettings size={15} />,
      keywords: 'settings updates server rollout',
      run: go(paths.settings),
    });

    items.push(
      {
        id: 'act:theme',
        group: 'quickActions',
        label: intl.formatMessage(theme === 'dark' ? paletteMessages.actLightTheme : paletteMessages.actDarkTheme),
        meta: intl.formatMessage(paletteMessages.actThemeMeta),
        icon: theme === 'dark' ? <IconSun size={15} /> : <IconMoon size={15} />,
        keywords: 'theme dark light mode appearance',
        run: () => {
          setPreference(theme === 'dark' ? 'light' : 'dark');
          onClose();
        },
      },
      {
        id: 'act:offline',
        group: 'quickActions',
        label: intl.formatMessage(paletteMessages.actOffline),
        meta: intl.formatMessage(paletteMessages.actOfflineMeta),
        icon: <IconDevices size={15} />,
        keywords: 'offline missing unreachable devices filter',
        run: go(`${paths.devices}?status=offline`),
      },
      {
        id: 'act:outsideSchedule',
        group: 'quickActions',
        label: intl.formatMessage(paletteMessages.actOutsideSchedule),
        meta: intl.formatMessage(paletteMessages.actOutsideScheduleMeta),
        icon: <IconDevices size={15} />,
        keywords: 'outside schedule quiet hours connectivity window filter',
        run: go(`${paths.devices}?status=outsideSchedule`),
      },
      {
        id: 'act:attention',
        group: 'quickActions',
        label: intl.formatMessage(paletteMessages.actAttention),
        meta: intl.formatMessage(paletteMessages.actAttentionMeta),
        icon: <IconDevices size={15} />,
        keywords: 'attention failed out of sync error filter',
        run: go(`${paths.devices}?status=attention`),
      },
    );

    return items;
  }, [
    devices,
    totalDevices,
    configs,
    apps,
    configMap,
    configDeviceStats,
    canConfigurations,
    canApps,
    canEnroll,
    canUsers,
    navigate,
    onClose,
    theme,
    setPreference,
    intl,
  ]);

  const results = useMemo(() => {
    const q = query.trim().toLowerCase();
    const caps: Record<PaletteGroup, number> = q
      ? { devices: 8, configurations: 5, apps: 5, navigate: 5, quickActions: 4 }
      : { devices: 5, configurations: 3, apps: 0, navigate: 4, quickActions: 3 };
    const counts: Record<string, number> = {};
    const scored = allItems
      .map((item) => ({ item, score: scoreMatch(item, q) }))
      .filter((x) => x.score > 0);
    if (q) scored.sort((a, b) => b.score - a.score);

    const grouped: { group: PaletteGroup; items: PaletteItem[] }[] = [];
    const order: PaletteGroup[] = q
      ? ['devices', 'configurations', 'apps', 'navigate', 'quickActions']
      : ['devices', 'quickActions', 'configurations', 'navigate'];

    for (const g of order) {
      const cap = caps[g];
      if (cap <= 0) continue;
      const list: PaletteItem[] = [];
      for (const s of scored) {
        if (s.item.group !== g) continue;
        if ((counts[g] ?? 0) >= cap) break;
        counts[g] = (counts[g] ?? 0) + 1;
        list.push(s.item);
      }
      if (list.length > 0) grouped.push({ group: g, items: list });
    }
    return grouped;
  }, [allItems, query]);

  const flat = useMemo(() => results.flatMap((g) => g.items), [results]);

  useEffect(() => {
    setActive(0);
  }, [query]);

  useEffect(() => {
    if (active >= flat.length && flat.length > 0) setActive(flat.length - 1);
  }, [active, flat.length]);

  useEffect(() => {
    const el = listRef.current?.querySelector<HTMLElement>('[data-active="true"]');
    el?.scrollIntoView({ block: 'nearest' });
  }, [active]);

  const onKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === 'Escape') {
      e.preventDefault();
      onClose();
      return;
    }
    if (e.key === 'ArrowDown' || (e.ctrlKey && e.key === 'n')) {
      e.preventDefault();
      if (flat.length) setActive((i) => (i + 1) % flat.length);
      return;
    }
    if (e.key === 'ArrowUp' || (e.ctrlKey && e.key === 'p')) {
      e.preventDefault();
      if (flat.length) setActive((i) => (i - 1 + flat.length) % flat.length);
      return;
    }
    if (e.key === 'Enter' && flat[active]) {
      e.preventDefault();
      flat[active].run();
    }
  };

  let runningIndex = -1;

  return createPortal(
    <div
      className="v2-cmd-backdrop"
      data-state={leaving ? 'closed' : 'open'}
      aria-hidden={leaving || undefined}
      inert={leaving}
      role="presentation"
      onAnimationEnd={onAnimationEnd}
      onMouseDown={(e) => {
        if (!leaving && e.target === e.currentTarget) onClose();
      }}
    >
      <div
        ref={dialogRef}
        className="v2-cmd"
        data-state={leaving ? 'closed' : 'open'}
        role="dialog"
        aria-modal="true"
        aria-label={intl.formatMessage(paletteMessages.dialogLabel)}
        onKeyDown={onKeyDown}
      >
        <div className="v2-cmd__head">
          <span className="v2-cmd__prefix" aria-hidden="true">
            <IconSearch size={16} />
          </span>
          <input
            ref={inputRef}
            type="text"
            className="v2-cmd__input"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder={intl.formatMessage(paletteMessages.searchPlaceholder)}
            aria-label={intl.formatMessage(paletteMessages.searchLabel)}
            spellCheck={false}
            autoComplete="off"
          />
          {loading ? <span className="v2-cmd__status">{intl.formatMessage(paletteMessages.syncing)}</span> : null}
          <kbd className="v2-kbd">Esc</kbd>
        </div>

        <div ref={listRef} className="v2-cmd__list" role="listbox" aria-label={intl.formatMessage(paletteMessages.resultsLabel)}>
          {results.length === 0 ? (
            <div className="v2-cmd__empty">
              <FormattedMessage {...paletteMessages.empty} values={{ query: query.trim() }} />
            </div>
          ) : (
            results.map((section) => {
              const heading = intl.formatMessage(GROUP_MESSAGE[section.group]);
              return (
                <div key={section.group} className="v2-cmd__section" role="group" aria-label={heading}>
                  <div className="v2-cmd__heading">{heading}</div>
                  {section.items.map((item) => {
                    runningIndex += 1;
                    const idx = runningIndex;
                    const isActive = idx === active;
                    return (
                      <button
                        key={item.id}
                        type="button"
                        role="option"
                        aria-selected={isActive}
                        data-active={isActive ? 'true' : undefined}
                        className={cx('v2-cmd__item', isActive && 'is-active')}
                        onMouseEnter={() => setActive(idx)}
                        onClick={() => item.run()}
                      >
                        <span className="v2-cmd__lead" aria-hidden="true">
                          {item.tone ? (
                            <span className={cx('v2-cmd__dot', `is-${item.tone}`)} />
                          ) : (
                            item.icon
                          )}
                        </span>
                        <span className="v2-cmd__primary">
                          <span className={cx('v2-cmd__label', item.mono && 'v2-mono')}>{item.label}</span>
                          {item.subCode ? <span className="v2-cmd__code">{item.subCode}</span> : null}
                          {item.statusLabel ? (
                            <span className="v2-visually-hidden">, {item.statusLabel}</span>
                          ) : null}
                        </span>
                        {item.pill ? <span className="v2-cmd__pill">{item.pill}</span> : null}
                        {item.meta ? (
                          <span className={cx('v2-cmd__meta', item.metaMono && 'v2-cmd__meta--mono')}>{item.meta}</span>
                        ) : null}
                        {item.recency ? (
                          <span className="v2-cmd__recency">
                            <RelativeTime value={item.recency} />
                          </span>
                        ) : null}
                        {isActive ? (
                          <span className="v2-cmd__enter" aria-hidden="true">
                            <IconEnter size={12} />
                          </span>
                        ) : null}
                      </button>
                    );
                  })}
                </div>
              );
            })
          )}
        </div>

        <div className="v2-cmd__foot">
          <span className="v2-cmd__hint">
            <kbd className="v2-kbd">↑</kbd>
            <kbd className="v2-kbd">↓</kbd>
            {intl.formatMessage(paletteMessages.hintMove)}
          </span>
          <span className="v2-cmd__hint">
            <kbd className="v2-kbd">
              <IconEnter size={11} />
            </kbd>
            {intl.formatMessage(paletteMessages.hintOpen)}
          </span>
          <span className="v2-cmd__hint v2-cmd__hint--right">
            <FormattedMessage
              {...paletteMessages.footerSummary}
              values={{ devices: totalDevices, configs: configs.length }}
            />
          </span>
        </div>
      </div>
    </div>,
    document.body,
  );
}

export { isEditableTarget };
