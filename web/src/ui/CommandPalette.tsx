import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { useNavigate } from 'react-router';
import { listApplications, type Application } from '../api/applications';
import { listConfigurations, type ConfigurationSummary } from '../api/configurations';
import { searchDevices, type DeviceView } from '../api/devices';
import { isOnline } from '../data/presence';
import { paths } from '../routes';
import { cx } from './cx';
import {
  IconApps,
  IconConfigurations,
  IconDevices,
  IconEnroll,
  IconMoon,
  IconOverview,
  IconSearch,
  IconSettings,
  IconSun,
  IconUsers,
} from './icons';
import { useTheme } from './theme';
import { useExit } from './useExit';
import './CommandPalette.css';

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
  at: number;
  devices: DeviceView[];
  configs: ConfigurationSummary[];
  apps: Application[];
}

const CACHE_TTL_MS = 20_000;

interface PaletteItem {
  id: string;
  group: 'Devices' | 'Configurations' | 'Apps' | 'Navigate' | 'Quick actions';
  label: string;
  meta?: string;
  mono?: boolean;
  tone?: 'online' | 'offline' | 'wiped';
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
  const hay = `${item.label} ${item.meta ?? ''} ${item.keywords}`.toLowerCase();
  const label = item.label.toLowerCase();
  if (label === q) return 100;
  if (label.startsWith(q)) return 80;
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
      aria-label="Open command search"
      aria-keyshortcuts="Meta+K Control+K"
    >
      <span className="v2-decktrigger__icon" aria-hidden="true">
        <IconSearch size={15} />
      </span>
      <span className="v2-decktrigger__label">Search</span>
      <span className="v2-decktrigger__keys" aria-hidden="true">
        <kbd className="v2-kbd">{isMac ? '⌘K' : 'Ctrl K'}</kbd>
      </span>
    </button>
  );
}

let sharedCache: PaletteCache | null = null;

function CommandPaletteDialog({
  leaving,
  onAnimationEnd,
  onClose,
}: {
  leaving: boolean;
  onAnimationEnd: (e: React.AnimationEvent) => void;
  onClose: () => void;
}) {
  const navigate = useNavigate();
  const { theme, setPreference } = useTheme();
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const [loading, setLoading] = useState(!sharedCache);
  const [devices, setDevices] = useState<DeviceView[]>(sharedCache?.devices ?? []);
  const [configs, setConfigs] = useState<ConfigurationSummary[]>(sharedCache?.configs ?? []);
  const [apps, setApps] = useState<Application[]>(sharedCache?.apps ?? []);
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
    if (sharedCache && Date.now() - sharedCache.at < CACHE_TTL_MS) return;
    let cancelled = false;
    setLoading(true);
    void Promise.allSettled([
      searchDevices({ pageSize: 100, pageNum: 1 }),
      listConfigurations(),
      listApplications(),
    ]).then(([devRes, cfgRes, appRes]) => {
      if (cancelled) return;
      const nextDevices = devRes.status === 'fulfilled' ? devRes.value.devices.items : [];
      const nextConfigs = cfgRes.status === 'fulfilled' ? cfgRes.value : [];
      const nextApps = appRes.status === 'fulfilled' ? appRes.value : [];
      sharedCache = { at: Date.now(), devices: nextDevices, configs: nextConfigs, apps: nextApps };
      setDevices(nextDevices);
      setConfigs(nextConfigs);
      setApps(nextApps);
      setLoading(false);
    });
    return () => {
      cancelled = true;
    };
  }, []);

  const configMap = useMemo(() => {
    const map = new Map<number, string>();
    for (const c of configs) map.set(c.id, c.name);
    return map;
  }, [configs]);

  const allItems = useMemo<PaletteItem[]>(() => {
    const go = (to: string) => () => {
      onClose();
      navigate(to);
    };
    const items: PaletteItem[] = [];

    for (const d of devices) {
      const cfgName = d.configurationId != null ? configMap.get(d.configurationId) : undefined;
      const tone: PaletteItem['tone'] = d.wipedAt != null ? 'wiped' : isOnline(d.lastUpdate) ? 'online' : 'offline';
      const metaParts = [d.description, cfgName, d.androidVersion ? `Android ${d.androidVersion}` : null].filter(Boolean);
      items.push({
        id: `dev:${d.id}`,
        group: 'Devices',
        label: d.number,
        meta: metaParts.join(' · ') || undefined,
        mono: true,
        tone,
        keywords: `${d.number} ${d.description ?? ''} ${d.serial ?? ''} ${d.imei ?? ''} ${cfgName ?? ''} device`,
        run: go(paths.device(d.number)),
      });
    }

    for (const c of configs) {
      items.push({
        id: `cfg:${c.id}`,
        group: 'Configurations',
        label: c.name,
        meta: c.description || 'Configuration',
        icon: <IconConfigurations size={15} />,
        keywords: `${c.name} ${c.description ?? ''} config policy kiosk`,
        run: go(paths.configuration(c.id)),
      });
    }

    for (const a of apps) {
      items.push({
        id: `app:${a.id ?? a.pkg}`,
        group: 'Apps',
        label: a.name || a.pkg || 'Application',
        meta: a.pkg,
        icon: <IconApps size={15} />,
        keywords: `${a.name ?? ''} ${a.pkg ?? ''} apk app`,
        run: go(paths.apps),
      });
    }

    items.push(
      {
        id: 'nav:overview',
        group: 'Navigate',
        label: 'Overview',
        meta: 'Fleet health & recent activity',
        icon: <IconOverview size={15} />,
        keywords: 'home dashboard overview fleet health',
        run: go(paths.overview),
      },
      {
        id: 'nav:devices',
        group: 'Navigate',
        label: 'Devices',
        meta: `${devices.length} enrolled`,
        icon: <IconDevices size={15} />,
        keywords: 'devices phones tablets fleet list',
        run: go(paths.devices),
      },
      {
        id: 'nav:configurations',
        group: 'Navigate',
        label: 'Configurations',
        meta: `${configs.length} policies`,
        icon: <IconConfigurations size={15} />,
        keywords: 'configurations profiles kiosk policies',
        run: go(paths.configurations),
      },
      {
        id: 'nav:apps',
        group: 'Navigate',
        label: 'Apps',
        meta: 'Custom APKs & F-Droid library',
        icon: <IconApps size={15} />,
        keywords: 'apps apk library fdroid',
        run: go(paths.apps),
      },
      {
        id: 'nav:enroll',
        group: 'Navigate',
        label: 'Enroll device',
        meta: 'Generate provisioning QR or token',
        icon: <IconEnroll size={15} />,
        keywords: 'enroll qr code provision setup add device',
        run: go(paths.enroll),
      },
      {
        id: 'nav:users',
        group: 'Navigate',
        label: 'Users',
        meta: 'Roles & operator access',
        icon: <IconUsers size={15} />,
        keywords: 'users admins roles accounts',
        run: go(paths.users),
      },
      {
        id: 'nav:settings',
        group: 'Navigate',
        label: 'Settings',
        meta: 'Server defaults, rollout & updates',
        icon: <IconSettings size={15} />,
        keywords: 'settings updates server rollout',
        run: go(paths.settings),
      },
    );

    items.push(
      {
        id: 'act:theme',
        group: 'Quick actions',
        label: theme === 'dark' ? 'Switch to Light theme' : 'Switch to Dark theme',
        meta: 'Toggle console appearance',
        icon: theme === 'dark' ? <IconSun size={15} /> : <IconMoon size={15} />,
        keywords: 'theme dark light mode appearance',
        run: () => {
          setPreference(theme === 'dark' ? 'light' : 'dark');
          onClose();
        },
      },
      {
        id: 'act:offline',
        group: 'Quick actions',
        label: 'View offline devices',
        meta: 'Filter Devices list by offline status',
        icon: <IconDevices size={15} />,
        keywords: 'offline missing unreachable devices filter',
        run: go(`${paths.devices}?status=offline`),
      },
      {
        id: 'act:attention',
        group: 'Quick actions',
        label: 'View devices needing attention',
        meta: 'Filter Devices list by configuration issues',
        icon: <IconDevices size={15} />,
        keywords: 'attention failed out of sync error filter',
        run: go(`${paths.devices}?status=attention`),
      },
    );

    return items;
  }, [devices, configs, apps, configMap, navigate, onClose, theme, setPreference]);

  const results = useMemo(() => {
    const q = query.trim().toLowerCase();
    const caps: Record<PaletteItem['group'], number> = q
      ? { Devices: 8, Configurations: 5, Apps: 5, Navigate: 5, 'Quick actions': 4 }
      : { Devices: 5, Configurations: 3, Apps: 0, Navigate: 4, 'Quick actions': 3 };
    const counts: Record<string, number> = {};
    const scored = allItems
      .map((item) => ({ item, score: scoreMatch(item, q) }))
      .filter((x) => x.score > 0);
    if (q) scored.sort((a, b) => b.score - a.score);

    const grouped: { group: PaletteItem['group']; items: PaletteItem[] }[] = [];
    const order: PaletteItem['group'][] = q
      ? ['Devices', 'Configurations', 'Apps', 'Navigate', 'Quick actions']
      : ['Devices', 'Quick actions', 'Configurations', 'Navigate'];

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
        className="v2-cmd"
        data-state={leaving ? 'closed' : 'open'}
        role="dialog"
        aria-modal="true"
        aria-label="MDMesh command palette"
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
            placeholder="Search devices, configurations, apps, or actions…"
            aria-label="Search fleet and commands"
            spellCheck={false}
            autoComplete="off"
          />
          {loading ? <span className="v2-cmd__status">Syncing…</span> : null}
          <kbd className="v2-kbd">Esc</kbd>
        </div>

        <div ref={listRef} className="v2-cmd__list" role="listbox" aria-label="Results">
          {results.length === 0 ? (
            <div className="v2-cmd__empty">
              No fleet matches for &ldquo;{query.trim()}&rdquo;
            </div>
          ) : (
            results.map((section) => (
              <div key={section.group} className="v2-cmd__section" role="group" aria-label={section.group}>
                <div className="v2-cmd__heading">{section.group}</div>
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
                      <span className={cx('v2-cmd__label', item.mono && 'v2-mono')}>{item.label}</span>
                      {item.meta ? <span className="v2-cmd__meta">{item.meta}</span> : null}
                      {isActive ? <span className="v2-cmd__enter" aria-hidden="true">↵</span> : null}
                    </button>
                  );
                })}
              </div>
            ))
          )}
        </div>

        <div className="v2-cmd__foot">
          <span className="v2-cmd__hint">
            <kbd className="v2-kbd">↑</kbd>
            <kbd className="v2-kbd">↓</kbd>
            Move
          </span>
          <span className="v2-cmd__hint">
            <kbd className="v2-kbd">↵</kbd>
            Open
          </span>
          <span className="v2-cmd__hint v2-cmd__hint--right">
            {devices.length} devices · {configs.length} configs
          </span>
        </div>
      </div>
    </div>,
    document.body,
  );
}

export { isEditableTarget };
