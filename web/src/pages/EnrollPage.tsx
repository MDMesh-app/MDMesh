import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { ApiError, isUnreachable } from '../api/client';
import { getConfigurations, getNewDevicesSetting, type Configuration, type NewDevicesSetting } from '../api/configurations';
import { mintEnrollToken, revokeAllEnrollTokens } from '../api/enroll';
import { getUpdateStatus, isPublic, type UpdateStatus } from '../api/updates';
import { agentUnavailable } from '../data/updateStatus';
import { getSwr, setSwr } from '../data/swrCache';
import { useNow } from '../data/useNow';
import { Link } from 'react-router';
import { defineMessage, defineMessages, useIntl, type IntlShape } from 'react-intl';
import { ARRIVAL_LABEL, arrivalNews, ARRIVALS_WATCH_MS, useArrivals, type Arrival } from '../enroll/arrivals';
import { addressProblem, wifiProblem } from '../enroll/checks';
import {
  agentApkUrl,
  agentPackage,
  buildProvisioningPayload,
  extrasInCode,
  extrasLeftOut,
  extrasUnchecked,
  parseExtraQrParameters,
  summarizeQrExtras,
  serverBaseUrl,
  type WifiSecurity,
} from '../enroll/provisioning';
import {
  Button,
  Callout,
  Card,
  CardHeader,
  Collapse,
  CopyField,
  Field,
  Grid,
  GridCell,
  IconAlert,
  IconSync,
  IconLock,
  IconWarning,
  Input,
  KeyValueList,
  MOBILE_QUERY,
  NumberedSteps,
  PageHeader,
  PasswordInput,
  Reveal,
  Select,
  Skeleton,
  TabPanel,
  Tabs,
  Toggle,
  useMediaQuery,
  useToast,
  type KeyValueItem,
  LinkButton,
  Modal,
  cx,
} from '../ui';
import { paths } from '../routes';
// Not from the barrel: QrPanel pulls in `qrcode`, which stays in this page's chunk.
import { Disclosure } from '../ui/Disclosure';
import { QrPanel } from '../ui/QrPanel';
import { EnrollAdbPanel } from './EnrollAdbPanel';
import './EnrollPage.css';
import { apiErrorText } from '../api/errorText';

const SECURITY_VALUES: WifiSecurity[] = ['WPA', 'WEP', 'NONE', 'EAP'];
/**
 * The installers bake a verified release's signing checksum into the build. Without it, enroll/provisioning.ts
 * falls back to the debug agent's package and checksum (we only read the flag here; the payload is built there).
 */
const RELEASE_BUILD = !!(import.meta.env as Record<string, string | undefined>).VITE_AGENT_CHECKSUM;
const METHOD_TABS = 'v2-enroll-method';
const STOPPED_LOOKING = `Stopped looking for new devices after ${ARRIVALS_WATCH_MS / 60_000} minutes.`;

type Method = 'qr' | 'token' | 'adb';
interface Minted {
  value: string;
  expiresAt?: number;
  /** When the server made it (server clock). */
  createdAt?: number;
  /** The devices it enrolls, as the server says (1 from a server whose tokens are all single-use). */
  maxUses: number;
  /** The server applied the chosen devices and validity; false: it predates them, and made a single-use 24 h code. */
  limitsApplied: boolean;
  /** The configuration choice it was made for: the code shows only with that configuration's setup entries. */
  cfgId: string;
}

/**
 * How many devices one code enrolls: one, a code to send to a customer, or a batch set up together. A code for several
 * works for anyone who has it until it expires, so it is bounded both ways.
 */
const USES_OPTIONS = [1, 10, 25, 100];
/** How long a code is valid. */
const VALID_OPTIONS: { hours: number; label: string }[] = [
  { hours: 24, label: '24 hours' },
  { hours: 72, label: '3 days' },
  { hours: 168, label: '7 days' },
  { hours: 720, label: '30 days' },
];

function usesText(n: number): string {
  return n === 1 ? 'One device, then it stops working' : `Up to ${n} devices, then it stops working`;
}

/** Codes for a batch this page replaced that may still work: how many, and when the last of them expires. */
interface Replaced {
  count: number;
  until?: number;
}

/** What to say about the codes this page replaced. */
function replacedText(r: Replaced): string {
  if (r.count === 1) {
    return `The code for a batch you replaced still works ${r.until ? `until ${fmtExpiry(r.until)}` : 'until it expires'}, for anyone who has it.`;
  }
  return `The ${r.count} codes for a batch you replaced still work ${r.until ? `until ${fmtExpiry(r.until)}` : 'until they expire'}, for anyone who has them.`;
}

/** Why stopping the codes failed, in words. */
function revokeError(err: unknown): string {
  if (err instanceof ApiError) {
    if (err.httpStatus === 404 || err.httpStatus === 405)
      return "This server can't stop codes. Update it, or wait for the codes to expire.";
    if (err.message === 'error.permission.denied')
      return "Your account can't stop codes: it needs permission to edit devices.";
    return apiErrorText(err) || "Couldn't stop the codes.";
  }
  return "Couldn't stop the codes.";
}

const messages = defineMessages({
  noDefault: {
    id: 'enroll.token.noDefault',
    defaultMessage:
      'This server has no configuration for new devices. Choose a configuration above, or set one on Settings.',
  },
  serverSetting: { id: 'enroll.config.serverSetting', defaultMessage: 'Use the server default' },
  noServerDefault: { id: 'enroll.config.noServerDefault', defaultMessage: 'No server default' },
  adbTab: { id: 'enroll.method.adb', defaultMessage: 'ADB' },
});

const serverDefaultText = defineMessages<{ named: { name: string } }>({
  named: { id: 'enroll.config.serverDefault', defaultMessage: 'Server default: {name}' },
});

/** Sentences for the token errors the server is known to send; anything else is shown as it comes (classic). */
function tokenError(err: unknown, intl: IntlShape): string {
  if (isUnreachable(err)) return apiErrorText(err);
  if (err instanceof ApiError) {
    if (err.message === 'error.configuration.not.found')
      return "That configuration doesn't exist any more, or your account can't use it. Pick another one.";
    if (err.message === 'error.permission.denied')
      return "Your account can't enroll devices: it needs permission to edit devices.";
    if (err.message === 'error.agent.token.maxUses') return 'A code can enroll 1 to 1000 devices.';
    if (err.message === 'error.agent.token.validHours') return 'A code can be valid for 1 hour to 30 days.';
    if (err.message === 'error.enrollment.no.default') return intl.formatMessage(messages.noDefault);
    return apiErrorText(err) || 'Couldn’t make a code.';
  }
  return 'Couldn’t make a code.';
}

/** Token expiry, short enough for the summary box: a token lives 30 days at most, so no year ("Oct 16, 1:54 PM"). */
function fmtExpiry(ms: number): string {
  const d = new Date(ms);
  if (Number.isNaN(d.getTime())) return '—';
  return d.toLocaleString(undefined, { month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' });
}

/** "in 7 days", "in 24 hours", "in 5 minutes", "in under a minute". */
function untilText(ms: number, now: number): string {
  const min = Math.floor((ms - now) / 60_000);
  if (min < 1) return 'in under a minute';
  if (min < 60) return `in ${min} minute${min === 1 ? '' : 's'}`;
  const hr = Math.round(min / 60);
  if (hr >= 48) return `in ${Math.round(hr / 24)} days`;
  return `in ${hr} hour${hr === 1 ? '' : 's'}`;
}

/** The clock, every `everyMs`, and also right at `at` (a code's expiry), so an expired code is never left up. */
function useNowUntil(everyMs: number, at?: number): number {
  const ticking = useNow(everyMs);
  const [expired, setExpired] = useState(0);
  useEffect(() => {
    if (at == null) return;
    const ms = at - Date.now();
    if (ms <= 0 || ms > 2 ** 31 - 1) return;
    const t = setTimeout(() => setExpired(Date.now()), ms + 50);
    return () => clearTimeout(t);
  }, [at]);
  return Math.max(ticking, expired);
}

/** How long a configuration choice must settle before a token is minted for it (arrowing through the select). */
const MINT_SETTLE_MS = 300;

function qrSteps(wifiInCode: boolean): ReactNode[] {
  return [
    'Factory-reset the device, or start with one fresh from the box.',
    'On the first welcome screen, tap the same spot six times.',
    wifiInCode
      ? 'Scan this code when the camera opens.'
      : 'Scan this code when the camera opens. Connect to Wi-Fi if the device asks.',
    'Wait a few minutes while the agent installs. The device then appears below, and under Devices.',
  ];
}

/** How long a piece of arrival news stays in the live region: read by then, and not left for browse mode to find. */
const NEWS_MS = 7000;

interface News {
  id: number;
  text: string;
  /** When it leaves the live region. */
  until: number;
}

/**
 * What a screen reader hears about the devices enrolling: each new device or change of state once, as it happens
 * (several at once counted), and that the page stopped looking. Each piece is its own keyed node that leaves after
 * {@link NEWS_MS}, as the toasts' announcements do: the same sentence twice (a second stop, two "Scanner: Online."
 * looks apart) is a new node, so it is read again. `active` false (no code yet, a server without the list): nothing.
 * `clear` empties it (Look again: the stop it says no longer holds).
 */
function useArrivalNews(arrivals: Arrival[], active: boolean, watching: boolean): { news: News[]; clear: () => void } {
  const [news, setNews] = useState<News[]>([]);
  const seq = useRef(0);
  const seen = useRef<Arrival[]>([]);
  const wasWatching = useRef(watching);
  useEffect(() => {
    if (!active) return;
    const lines = arrivalNews(seen.current, arrivals);
    seen.current = arrivals;
    if (wasWatching.current && !watching) lines.push(STOPPED_LOOKING);
    wasWatching.current = watching;
    if (!lines.length) return;
    const id = ++seq.current;
    setNews((n) => [...n.slice(-4), { id, text: lines.join(' '), until: Date.now() + NEWS_MS }]);
  }, [arrivals, active, watching]);
  useEffect(() => {
    if (!news.length) return;
    const t = setTimeout(
      () => setNews((n) => n.filter((x) => x.until > Date.now())),
      Math.max(0, news[0].until - Date.now()) + 1,
    );
    return () => clearTimeout(t);
  }, [news]);
  const clear = useCallback(() => setNews([]), []);
  return { news, clear };
}

/** The Setup fact: what the chosen configuration's Extra QR parameters add to the code. */
const setupMessages = defineMessages({
  label: { id: 'enroll.setup.label', defaultMessage: 'Setup' },
  mobileData: { id: 'enroll.setup.mobileData', defaultMessage: 'mobile data' },
  hiddenWifi: { id: 'enroll.setup.hiddenWifi', defaultMessage: 'hidden Wi-Fi' },
  nothing: { id: 'enroll.setup.nothing', defaultMessage: 'Nothing added' },
  loading: { id: 'enroll.setup.loading', defaultMessage: 'Loading the configurations' },
});
const setupWifiLeftOut = defineMessage<{ count: number }>({
  id: 'enroll.setup.wifiLeftOut',
  defaultMessage:
    '{count, plural, one {# Wi-Fi entry left out} other {# Wi-Fi entries left out}}: Wi-Fi comes from this page (and the configuration\'s setup Wi-Fi)',
});
const setupNotKnown = defineMessages({
  serverDefault: {
    id: 'enroll.setup.serverDefault',
    defaultMessage: "Not added: choose a configuration to add its setup entries (the page can't tell which one is the server default)",
  },
  notLoaded: {
    id: 'enroll.setup.notLoaded',
    defaultMessage: "Not added: the configurations didn't load, so the code has no configuration's setup entries",
  },
});
const setupUnsupported = defineMessage<{ count: number }>({
  id: 'enroll.setup.unsupported',
  defaultMessage:
    "{count, plural, one {# entry left out} other {# entries left out}}: not a provisioning entry's name, or a value the entry doesn't take",
});
const setupOthers = defineMessage<{ count: number; unchecked: number }>({
  id: 'enroll.setup.others',
  defaultMessage:
    '{count, plural, one {# other entry} other {# other entries}}{unchecked, plural, =0 {} other { (# not checked by MDMesh)}}',
});
const setupProtectedLeftOut = defineMessage<{ summary: string; count: number }>({
  id: 'enroll.setup.protectedLeftOut',
  defaultMessage: '{summary} ({count} protected left out)',
});
const setupUnreadable = defineMessage<{ summary: string }>({
  id: 'enroll.setup.unreadable',
  defaultMessage: '{summary} (Extra QR parameters left out: they are not one JSON object)',
});

/** Enroll. Classic: pages/EnrollPage.tsx. */
const wifiMessages = defineMessages({
  wpa: {
    id: 'enroll.wifi.wpa',
    defaultMessage: 'Also joins WPA2/WPA3 networks, with WPA3 where the phone supports it.',
    description: 'Under WPA / WPA2 in the Wi-Fi Security menu: a QR code has no WPA3 choice (Android setup has none)',
  },
  wep: { id: 'enroll.wifi.wep', defaultMessage: 'Older networks.', description: 'Under WEP in the Wi-Fi Security menu' },
  open: { id: 'enroll.wifi.open', defaultMessage: 'No password.', description: 'Under Open in the Wi-Fi Security menu' },
  inCode: {
    id: 'enroll.wifi.inCode',
    defaultMessage: 'The password is written into the QR code. Anyone who photographs the code can read it.',
  },
  thisCodeOnly: {
    id: 'enroll.wifi.thisCodeOnly',
    defaultMessage: 'Changes here only affect this code.',
    description: 'Under the Choose card title while Wi-Fi is on: editing here does not change the configuration',
  },
});
const wifiFilledFrom = defineMessage<{ from: string }>({
  id: 'enroll.wifi.filledFrom',
  defaultMessage: 'Wi-Fi filled in from {from}. Changes here only affect this code.',
  description: 'Under the Choose card title while Wi-Fi is on and came from the chosen configuration',
});

export function EnrollPage() {
  const intl = useIntl();
  const toast = useToast();
  const mobile = useMediaQuery(MOBILE_QUERY);
  // Phones put the code first (below), so the cards drop their step numbers rather than show 2 above 1.
  const step = (n: number) => (mobile ? undefined : n);

  const [method, setMethod] = useState<Method>('qr');
  const [cfgId, setCfgId] = useState('');
  /** The configuration for new devices; undefined while loading, null when unknown (an older server, a failure). */
  const [serverDefault, setServerDefault] = useState<NewDevicesSetting | null | undefined>(() =>
    getSwr<NewDevicesSetting | null>('enroll:serverDefault'),
  );
  const [uses, setUses] = useState(1);
  const [validHours, setValidHours] = useState(24);
  /** null while loading. */
  const [configs, setConfigs] = useState<Configuration[] | null>(() => getSwr<Configuration[]>('enroll:configs') ?? null);
  const [configsFailed, setConfigsFailed] = useState(false);

  const [wifiOn, setWifiOn] = useState(false);
  const [wifiSsid, setWifiSsid] = useState('');
  const [wifiPass, setWifiPass] = useState('');
  const [wifiSec, setWifiSec] = useState<WifiSecurity>('WPA');
  /** The configuration the Wi-Fi fields were filled from (null: nothing saved there, or typed by hand). */
  const [wifiFrom, setWifiFrom] = useState<string | null>(null);

  const [token, setToken] = useState<Minted | null>(null);
  const [minting, setBusy] = useState(false);
  /** The first code waits for the configuration list and the server default, so it is never minted for none. */
  const [mintReady, setMintReady] = useState(false);
  const busy = minting || !mintReady;
  const [tokError, setTokError] = useState<string | null>(null);
  const mintSeq = useRef(0);
  const minted = useRef(false);
  /** The code last shown, to tell whether a new one replaces a code for a batch that still works. */
  const shown = useRef<Minted | null>(null);
  const [replaced, setReplaced] = useState<Replaced | null>(null);
  const [stopOpen, setStopOpen] = useState(false);
  const [stopping, setStopping] = useState(false);
  const [stopError, setStopError] = useState<string | null>(null);
  const now = useNowUntil(30_000, token?.expiresAt);
  /** Server time of the first code made on this visit: devices enrolled since then show up on the page. */
  const [since, setSince] = useState<number | undefined>(undefined);
  const { arrivals, watching, unsupported: arrivalsUnsupported, watchAgain } = useArrivals(since);
  const { news: arrivalSaid, clear: clearArrivalNews } = useArrivalNews(arrivals, since != null && !arrivalsUnsupported, watching);
  const arrivalsHead = useRef<HTMLHeadingElement>(null);
  const lookAgain = () => {
    clearArrivalNews();
    watchAgain();
    // "Look again" goes away when the page looks again: keep focus on the list instead of losing it to the page.
    arrivalsHead.current?.focus();
  };

  const [update, setUpdate] = useState<UpdateStatus | null>(null);

  const loadConfigs = useCallback(() => {
    setConfigsFailed(false);
    if (!getSwr<Configuration[]>('enroll:configs')) setConfigs(null);
    getConfigurations()
      .then((list) => {
        const sorted = [...list].sort((a, b) => a.name.localeCompare(b.name));
        setSwr('enroll:configs', sorted);
        setConfigs(sorted);
      })
      .catch(() => {
        setConfigs((prev) => prev ?? []);
        setConfigsFailed(true);
      });
  }, []);

  useEffect(() => {
    loadConfigs();
  }, [loadConfigs]);

  // The mirrored agent's version, for the footer. Only meaningful when the code points at the release mirror.
  useEffect(() => {
    if (!RELEASE_BUILD) return;
    let cancelled = false;
    void getUpdateStatus().then((s) => {
      if (!cancelled) setUpdate(isPublic(s) ? null : s);
    });
    return () => {
      cancelled = true;
    };
  }, []);

  const selected = useMemo(() => configs?.find((c) => String(c.id) === cfgId) ?? null, [configs, cfgId]);
  // Resolve the server-default configuration too when the list has it, so ADB can show its USB debugging policy.
  const effectiveConfig = useMemo(() => {
    if (selected) return selected;
    if (!cfgId && serverDefault?.configurationId != null) {
      return configs?.find((c) => c.id === serverDefault.configurationId) ?? null;
    }
    return null;
  }, [selected, cfgId, serverDefault, configs]);

  useEffect(() => {
    const ctl = new AbortController();
    getNewDevicesSetting(ctl.signal).then(
      (d) => {
        const val = d ?? null;
        setSwr('enroll:serverDefault', val);
        setServerDefault(val);
      },
      () => !ctl.signal.aborted && setServerDefault((prev) => (prev === undefined ? null : prev)),
    );
    return () => ctl.abort();
  }, []);
  // With no server default, the first code is for the first configuration instead.
  const noServerDefault = serverDefault != null && serverDefault.configurationId == null;
  useEffect(() => {
    if (!configs || serverDefault === undefined) return;
    if (noServerDefault && configs.length) setCfgId((id) => id || String(configs[0].id));
    setMintReady(true);
  }, [configs, serverDefault, noServerDefault]);

  // Choosing a configuration fills the Wi-Fi fields from its saved enrollment Wi-Fi (still editable). The server
  // setting keeps what is there, but it no longer came from a configuration.
  useEffect(() => {
    if (!selected) {
      if (configs) setWifiFrom(null);
      return;
    }
    const ssid = typeof selected.wifiSSID === 'string' ? selected.wifiSSID : '';
    const sec = typeof selected.wifiSecurityType === 'string' ? selected.wifiSecurityType : '';
    setWifiSsid(ssid);
    setWifiPass(typeof selected.wifiPassword === 'string' ? selected.wifiPassword : '');
    setWifiSec((SECURITY_VALUES as string[]).includes(sec) ? (sec as WifiSecurity) : 'WPA');
    setWifiOn(!!ssid.trim());
    setWifiFrom(ssid.trim() ? selected.name : null);
  }, [selected, configs]);

  /**
   * Mint a token for `maxUses` devices, valid `hours`, bound to configuration `id` ('' = none: the server's setting
   * for new devices). The latest call wins. `keep` leaves the current code up while a new one for the SAME choices is
   * minted ("New code"); changing a choice clears it, so a code never carries a token for other choices.
   */
  const generate = useCallback(async (id: string, keep: boolean, maxUses: number, hours: number) => {
    const seq = ++mintSeq.current;
    const n = Number(id);
    // A new code doesn't stop the one it replaces. For a batch that one keeps working for anyone who has it: say so,
    // and offer to stop it (a single-use code is less of a worry, and the page never showed it to anyone else).
    const prev = shown.current;
    shown.current = null;
    if (prev && prev.maxUses > 1 && !(prev.expiresAt && prev.expiresAt <= Date.now())) {
      setReplaced((r) => ({
        count: (r?.count ?? 0) + 1,
        until: Math.max(r?.until ?? 0, prev.expiresAt ?? 0) || undefined,
      }));
    }
    setBusy(true);
    setTokError(null);
    if (!keep) setToken(null);
    try {
      const res = await mintEnrollToken(Number.isFinite(n) && n > 0 ? n : undefined, { maxUses, validHours: hours });
      if (seq !== mintSeq.current) return;
      const applied = typeof res.maxUses === 'number';
      const devices = typeof res.maxUses === 'number' ? res.maxUses : 1;
      if (res.token) {
        const createdAt = typeof res.createdAt === 'number' ? res.createdAt : undefined;
        const next = { value: res.token, expiresAt: res.expiresAt, createdAt, maxUses: devices, limitsApplied: applied, cfgId: id };
        shown.current = next;
        setToken(next);
        if (createdAt != null) setSince((s) => s ?? createdAt);
      } else setTokError('The server did not return a token.');
    } catch (err) {
      if (seq === mintSeq.current) setTokError(tokenError(err, intl));
    } finally {
      if (seq === mintSeq.current) setBusy(false);
    }
  }, [intl]);

  // The token binds the device to the configuration and its limits server-side: mint again whenever a choice changes.
  // The first code is minted at once; a later choice waits until it settles, so arrowing through a select mints one
  // token (each lives until it expires), not one per option passed. The old code goes at once: it is for other choices.
  useEffect(() => {
    if (!mintReady) return;
    if (minted.current) {
      ++mintSeq.current; // drop an answer still on its way for the previous choice
      setToken(null);
      setTokError(null);
      setBusy(true);
    }
    const t = setTimeout(
      () => {
        minted.current = true;
        void generate(cfgId, false, uses, validHours);
      },
      minted.current ? MINT_SETTLE_MS : 0,
    );
    return () => clearTimeout(t);
  }, [cfgId, uses, validHours, generate, mintReady]);

  const newCode = () => void generate(cfgId, true, uses, validHours);

  /** Stop every code that still works, then make a new one for the current choices (the shown one stopped too). */
  const stopAll = async () => {
    setStopping(true);
    setStopError(null);
    try {
      const res = await revokeAllEnrollTokens();
      shown.current = null;
      setReplaced(null);
      setStopOpen(false);
      const n = typeof res.revoked === 'number' ? res.revoked : null;
      toast.push(
        'ok',
        'Codes stopped',
        n === null ? 'Every enrollment code stopped working. A new code is ready.' : `${n} code${n === 1 ? '' : 's'} stopped working. A new code is ready.`,
      );
      void generate(cfgId, false, uses, validHours);
    } catch (err) {
      setStopError(revokeError(err));
    } finally {
      setStopping(false);
    }
  };
  const openStop = () => {
    setStopError(null);
    setStopOpen(true);
  };

  const givesName = selected?.name ?? (cfgId ? `Configuration #${cfgId}` : 'Server default');
  // What the code does, not what was asked: an older server ignores both choices and makes a single-use 24 h code.
  const limitsIgnored = !!token && !token.limitsApplied && (uses !== 1 || validHours !== 24);
  let devicesHelp: string;
  if (limitsIgnored) {
    devicesHelp =
      'This server makes single-use codes, valid for 24 hours, whatever is chosen here. Update it to set up a batch with one code.';
  } else if (uses === 1) {
    devicesHelp = 'One device, then the code stops working: the one to send a customer.';
  } else {
    devicesHelp = `Anyone with this code can enroll up to ${uses} devices until it expires, or until you stop all codes. Share it only with whoever sets them up.`;
  }
  const ssid = wifiSsid.trim();
  const wifiIssue = wifiOn ? wifiProblem({ ssid: wifiSsid, password: wifiPass, security: wifiSec }) : null;
  const wifiInCode = wifiOn && !!ssid && !wifiIssue;
  // The code carries this page's address (see enroll/provisioning.ts); compare it with the server's own setting, which
  // every configuration carries.
  const serverSetting = useMemo(
    () => configs?.map((c) => c.baseUrl).find((v): v is string => typeof v === 'string' && v.trim() !== '') ?? null,
    [configs],
  );
  const address = useMemo(() => addressProblem(serverBaseUrl(), serverSetting), [serverSetting]);
  const expired = !!token?.expiresAt && token.expiresAt <= now;
  // The chosen configuration's Extra QR parameters (Enrollment section): added to the code, protected entries aside.
  const qrExtras = useMemo(() => parseExtraQrParameters(selected?.qrParameters), [selected]);
  const extrasText = useMemo(() => {
    // What goes in the code (Wi-Fi entries only with the page's own network), as buildProvisioningPayload adds it.
    const sum = summarizeQrExtras(extrasInCode(qrExtras.entries, wifiInCode));
    const leftOut = extrasLeftOut(qrExtras.entries, wifiInCode);
    const wifiLeftOut = leftOut.wifi.length;
    const unsupported = leftOut.unsupported.length + leftOut.invalid.length;
    const unchecked = extrasUnchecked(qrExtras.entries, wifiInCode).length;
    const parts = [
      sum.locale,
      sum.timeZone,
      sum.mobileData ? intl.formatMessage(setupMessages.mobileData) : null,
      sum.hiddenWifi ? intl.formatMessage(setupMessages.hiddenWifi) : null,
      sum.others > 0 ? intl.formatMessage(setupOthers, { count: sum.others, unchecked }) : null,
      wifiLeftOut > 0 ? intl.formatMessage(setupWifiLeftOut, { count: wifiLeftOut }) : null,
      unsupported > 0 ? intl.formatMessage(setupUnsupported, { count: unsupported }) : null,
    ].filter((x): x is string => !!x);
    return parts.join(' · ');
  }, [qrExtras, intl, wifiInCode]);
  // A code goes only with the setup entries of the configuration it was made for: right after another configuration is
  // chosen, the old code is still here for a render while the new configuration's entries already are.
  const payload = useMemo(
    () =>
      token && token.cfgId === cfgId
        ? buildProvisioningPayload(
            token.value,
            wifiInCode ? { ssid: wifiSsid, password: wifiPass, security: wifiSec } : undefined,
            qrExtras.entries,
          )
        : null,
    [token, cfgId, wifiInCode, wifiSsid, wifiPass, wifiSec, qrExtras],
  );

  let expiresValue: ReactNode = busy ? (
    <>
      <Skeleton width="12em" />
      <span className="v2-visually-hidden">Making a code</span>
    </>
  ) : (
    '—'
  );
  if (token?.expiresAt) {
    expiresValue = expired ? (
      <span className="v2-enroll__expired">Expired {fmtExpiry(token.expiresAt)}</span>
    ) : (
      `${fmtExpiry(token.expiresAt)} (${untilText(token.expiresAt, now)})`
    );
  }
  // `forQr`: the facts about the QR code only (its Wi-Fi, its setup entries); a token alone carries neither.
  const facts = (forQr: boolean): KeyValueItem[] => [
    // What the code carries, named plainly (the picker's "Use the server default" is an instruction, not a name).
    { key: 'configuration', label: 'Configuration', value: givesName },
    ...(forQr && wifiOn
      ? [{ key: 'wifi', label: 'Joins Wi-Fi', value: wifiIssue ? 'Not in the code (see Wi-Fi above)' : ssid || 'No network name yet' }]
      : []),
    // Without the chosen configuration (server default, or the list didn't load), the code has none of its entries: say so.
    ...(forQr && !selected
      ? [{
          key: 'qrExtras',
          label: intl.formatMessage(setupMessages.label),
          value: intl.formatMessage(
            configs === null ? setupMessages.loading : configsFailed ? setupNotKnown.notLoaded : setupNotKnown.serverDefault,
          ),
        }]
      : []),
    ...(forQr && selected
      ? [{
          key: 'qrExtras',
          label: intl.formatMessage(setupMessages.label),
          value: qrExtras.error
            ? intl.formatMessage(setupUnreadable, { summary: extrasText || intl.formatMessage(setupMessages.nothing) })
            : qrExtras.ignored.length
              ? intl.formatMessage(setupProtectedLeftOut, {
                  summary: extrasText || intl.formatMessage(setupMessages.nothing),
                  count: qrExtras.ignored.length,
                })
              : extrasText || intl.formatMessage(setupMessages.nothing),
        }]
      : []),
    { key: 'use', label: 'Use', value: usesText(token?.maxUses ?? uses) },
    { key: 'expires', label: 'Expires', value: expiresValue },
  ];

  const agentVersion = RELEASE_BUILD && update?.apk?.available ? update.apk.version : null;
  // No agent to download: a QR code would fail on the device, so the page says why instead of showing one.
  const noAgent = RELEASE_BUILD && agentUnavailable(update);

  const configHelp = configsFailed ? (
    <>
      Couldn&rsquo;t load configurations, so the code uses the server default.{' '}
      <LinkButton tone="inline" onClick={loadConfigs}>
        Retry
      </LinkButton>
    </>
  ) : (
    'New devices start with it. The code is tied to it, so pick before you share it.'
  );

  const chooseCard = (
    <Card gap={16} aria-labelledby="v2-enroll-choose" className="v2-enroll__choose">
      <CardHeader
        number={step(1)}
        of={2}
        title="Choose what the device gets"
        titleId="v2-enroll-choose"
      />
      <Field label="Configuration" help={configHelp}>
        <Select value={cfgId} onChange={(e) => setCfgId(e.target.value)} disabled={configs === null}>
          {configs === null ? (
            <option value={cfgId}>Loading configurations</option>
          ) : (
            <>
              <option value="" disabled={noServerDefault}>
                {serverDefault?.configurationId != null && serverDefault.name
                  ? intl.formatMessage(serverDefaultText.named, { name: serverDefault.name })
                  : intl.formatMessage(noServerDefault ? messages.noServerDefault : messages.serverSetting)}
              </option>
              {configsFailed && cfgId ? <option value={cfgId}>{`Configuration #${cfgId}`}</option> : null}
              {configs.map((c) => (
                <option key={String(c.id)} value={String(c.id)}>
                  {c.name}
                </option>
              ))}
            </>
          )}
        </Select>
      </Field>

      <div className="v2-enroll__limits">
        <Field label="Devices" help={devicesHelp}>
          <Select value={String(uses)} onChange={(e) => setUses(Number(e.target.value))}>
            {USES_OPTIONS.map((n) => (
              <option key={n} value={String(n)}>
                {n === 1 ? 'One device' : `Up to ${n} devices`}
              </option>
            ))}
          </Select>
        </Field>
        <Field label="Valid for">
          <Select value={String(validHours)} onChange={(e) => setValidHours(Number(e.target.value))}>
            {VALID_OPTIONS.map((o) => (
              <option key={o.hours} value={String(o.hours)}>
                {o.label}
              </option>
            ))}
          </Select>
        </Field>
      </div>

      <div className="v2-enroll__wifi">
        <div className="v2-enroll__wifirow">
          <div className="v2-enroll__wifitext">
            <span id="v2-enroll-wifi" className="v2-enroll__wifilabel">
              Join Wi-Fi during setup
            </span>
            <span id="v2-enroll-wifi-help" className="v2-enroll__help">
              Only needed if the device can&rsquo;t reach the server on mobile data.
            </span>
          </div>
          <Toggle
            checked={wifiOn}
            onChange={setWifiOn}
            showState={false}
            aria-controls="v2-enroll-wifi-fields"
            aria-labelledby="v2-enroll-wifi"
            aria-describedby="v2-enroll-wifi-help"
          />
        </div>
        {/* Opens in place, and keeps what was typed while it is off (the code leaves it out then: wifiInCode). */}
        <Reveal open={wifiOn} id="v2-enroll-wifi-fields">
          <div className="v2-enroll__wififields">
            <div className="v2-enroll__wifigrid">
              <Field label="Network name" className="v2-enroll__wide">
                <Input
                  value={wifiSsid}
                  onChange={(e) => setWifiSsid(e.target.value)}
                  placeholder="Office-WiFi"
                  autoComplete="off"
                  spellCheck={false}
                />
              </Field>
              <Field label="Security">
                <Select
                  value={wifiSec}
                  aria-describedby={wifiIssue ? 'v2-enroll-wifi-issue' : undefined}
                  onChange={(e) => setWifiSec(e.target.value as WifiSecurity)}
                >
                  <option value="WPA" data-description={intl.formatMessage(wifiMessages.wpa)}>
                    WPA / WPA2
                  </option>
                  <option value="WEP" data-description={intl.formatMessage(wifiMessages.wep)}>
                    WEP
                  </option>
                  <option value="NONE" data-description={intl.formatMessage(wifiMessages.open)}>
                    Open
                  </option>
                  {wifiSec === 'EAP' ? <option value="EAP">EAP (from the configuration)</option> : null}
                </Select>
              </Field>
              {wifiSec !== 'NONE' ? (
                <Field label="Wi-Fi password">
                  <PasswordInput
                    size="md"
                    value={wifiPass}
                    onChange={(e) => setWifiPass(e.target.value)}
                    autoComplete="new-password"
                    aria-describedby={wifiIssue ? 'v2-enroll-wifi-issue' : undefined}
                  />
                </Field>
              ) : null}
            </div>
            {/* One quiet line inside the Wi-Fi reveal (never shifts fields above the toggle). */}
            <p
              role="status"
              id={wifiIssue ? 'v2-enroll-wifi-issue' : undefined}
              className={cx('v2-enroll__wifinote', wifiIssue && 'is-warn')}
            >
              {wifiIssue ? (
                <>
                  <IconWarning size={14} />
                  {wifiIssue}
                </>
              ) : wifiSec !== 'NONE' ? (
                <>
                  <IconLock size={14} />
                  {wifiFrom
                    ? `${intl.formatMessage(wifiFilledFrom, { from: wifiFrom })} ${intl.formatMessage(wifiMessages.inCode)}`
                    : `${intl.formatMessage(wifiMessages.inCode)} ${intl.formatMessage(wifiMessages.thisCodeOnly)}`}
                </>
              ) : (
                wifiFrom
                  ? intl.formatMessage(wifiFilledFrom, { from: wifiFrom })
                  : intl.formatMessage(wifiMessages.thisCodeOnly)
              )}
            </p>
          </div>
        </Reveal>
      </div>
    </Card>
  );

  const qrPanel = noAgent ? (
    <div className="v2-qr">
      <div className="v2-qr__frame v2-enroll__qrwait" role="status">
        No QR code: there is no agent to install yet.
      </div>
    </div>
  ) : payload && !expired ? (
      <QrPanel
        value={payload}
        label={`Enrollment QR code for ${givesName}`}
        onNewCode={newCode}
        newCodeBusy={busy}
        fullScreenTitle={`Scan to enroll: ${givesName}`}
        fullScreenNote={`${(token?.maxUses ?? 1) === 1 ? 'Single-use' : `For up to ${token?.maxUses} devices`}.${
          token?.expiresAt ? ` Expires ${fmtExpiry(token.expiresAt)}.` : ''
        }`}
      />
    ) : (
      <div className="v2-qr">
        <div className="v2-qr__frame v2-enroll__qrwait" role="status">
          {busy ? (
            <>
              <Skeleton height="100%" className="v2-enroll__qrskel" />
              <span className="v2-visually-hidden">Making a code</span>
            </>
          ) : expired ? (
            'This code has expired.'
          ) : (
            'No code yet.'
          )}
        </div>
        <div className="v2-qr__actions">
          <Button icon={<IconSync size={14} />} onClick={newCode} pending={busy} pendingLabel="Making a code">
            New code
          </Button>
        </div>
      </div>
    );

  const enrollCard = (
    <Card gap={16} aria-labelledby="v2-enroll-device" className="v2-enroll__device">
      <CardHeader
        number={step(2)}
        of={2}
        title="Enroll the device"
        titleId="v2-enroll-device"
        actions={
          <Tabs
            size="md"
            idBase={METHOD_TABS}
            aria-label="Method"
            value={method}
            onChange={setMethod}
            items={[
              { key: 'qr', label: 'QR code' },
              { key: 'token', label: 'Token' },
              { key: 'adb', label: intl.formatMessage(messages.adbTab) },
            ]}
          />
        }
      />
      {noAgent ? (
        <Callout tone="alert" icon={<IconAlert />}>
          This server has no agent app to give new devices, so a device that scans a code can&rsquo;t install it. The
          updater hasn&rsquo;t verified an agent for this server: GitHub didn&rsquo;t answer (it tries again every few
          minutes), the release this server runs has a signed manifest that doesn&rsquo;t check out, or no release with
          an agent was found (is <span className="v2-mono">GITHUB_REPO</span> set?). See Settings &rarr; Updates and the
          updater&rsquo;s log. Devices that already run the agent can still use a token.
        </Callout>
      ) : null}
      {/* Pre-flight problems, not failures: amber (nothing has gone wrong yet; the admin can still fix it here). This
          and the no-agent warning are facts of the page as it loads, not news, so no live region reads them out. */}
      {address ? (
        <Callout tone="warn" icon={<IconWarning size={16} />}>
          {address.text}
        </Callout>
      ) : null}
      <Collapse show={!!tokError}>
        {tokError ? (
          <Callout tone="alert" role="alert" icon={<IconAlert />} className="v2-errorstate">
            <span className="v2-errorstate__text">{tokError}</span>
            <Button size="sm" onClick={newCode} disabled={busy}>
              Retry
            </Button>
          </Callout>
        ) : null}
      </Collapse>
      <Collapse show={!!(expired && !busy)}>
        {expired && !busy ? (
          <Callout tone="warn" icon={<IconWarning size={16} />} role="status">
            This code has expired. Make a new one before you enroll a device.
          </Callout>
        ) : null}
      </Collapse>
      <Collapse show={!!(replaced && !(replaced.until && replaced.until <= now))}>
        {replaced && !(replaced.until && replaced.until <= now) ? (
          <Callout tone="warn" icon={<IconWarning size={16} />} role="status">
            {replacedText(replaced)}{' '}
            <LinkButton tone="inline" onClick={openStop}>
              Stop all codes
            </LinkButton>
          </Callout>
        ) : null}
      </Collapse>
      <TabPanel idBase={METHOD_TABS} tabKey={method} className="v2-enroll__panel">
        {method === 'qr' ? (
          <div className="v2-enroll__qrtab">
            <div className="v2-enroll__cols">
              {qrPanel}
              <KeyValueList variant="facts" items={facts(true)} className="v2-enroll__facts" />
            </div>
            <Disclosure className="v2-enroll__how" summary="How to scan the code">
              <NumberedSteps steps={qrSteps(wifiInCode)} />
            </Disclosure>
          </div>
        ) : method === 'token' ? (
          <div className="v2-enroll__token">
            {token && !expired ? (
              <Field label="Enrollment token">
                <CopyField
                  value={token.value}
                  onCopied={() => toast.push('ok', 'Token copied', 'Enrollment token copied to clipboard.')}
                />
              </Field>
            ) : busy ? (
              <div role="status" className="v2-enroll__tokenwait">
                <Skeleton height="control" />
                <span className="v2-visually-hidden">Making a token</span>
              </div>
            ) : (
              <span className="v2-enroll__tokenwait" role="status">
                {expired ? 'This token has expired.' : 'No token yet.'}
              </span>
            )}
            <div>
              <Button icon={<IconSync size={14} />} onClick={newCode} pending={busy} pendingLabel="Making a token">
                New token
              </Button>
            </div>
            <KeyValueList variant="facts" items={facts(false)} />
            <p className="v2-enroll__note">
              For headless or scripted provisioning: pass it as{' '}
              <span className="v2-mono">com.mdmesh.ENROLL_TOKEN</span>, with{' '}
              <span className="v2-mono">com.mdmesh.SERVER_URL</span> set to the server address. Scanning the QR code
              is the usual way.
            </p>
          </div>
        ) : (
          <EnrollAdbPanel
            token={token && token.cfgId === cfgId ? token.value : null}
            expired={expired}
            busy={busy}
            agentPackage={agentPackage()}
            serverUrl={serverBaseUrl()}
            apkUrl={agentApkUrl()}
            noAgent={noAgent}
            config={effectiveConfig}
            configName={givesName}
            facts={facts(false)}
            onNewToken={newCode}
          />
        )}
      </TabPanel>
      {/* Not the list: a look every 5 s would re-read all of it. Each new device or change of state, once. */}
      <div className="v2-visually-hidden" role="status">
        {arrivalSaid.map((n) => (
          <p key={n.id}>{n.text}</p>
        ))}
      </div>
    </Card>
  );

  const arrivalsCard = (
    <Card gap={12} aria-labelledby="v2-enroll-arrivals" className="v2-enroll__arrivals">
      <div className="v2-cardhead">
        <div className="v2-cardhead__text">
          <h2 id="v2-enroll-arrivals" className="v2-cardhead__title v2-enroll__arrivalshead" tabIndex={-1} ref={arrivalsHead}>
            Enrolled while this page is open
          </h2>
        </div>
      </div>
      {!watching ? (
        <span className="v2-enroll__help">
          {STOPPED_LOOKING}{' '}
          <LinkButton tone="inline" onClick={lookAgain}>
            Look again
          </LinkButton>
        </span>
      ) : null}
      {arrivals.length === 0 ? (
        watching ? (
          <span className="v2-enroll__help">No device yet. A device shows here within seconds of enrolling.</span>
        ) : null
      ) : (
        <ul className="v2-enroll__arrivallist" aria-labelledby="v2-enroll-arrivals">
          {arrivals.map((a) => (
            <li key={a.number}>
              <Link to={paths.device(a.number)}>{a.name}</Link>
              <span className={`v2-enroll__arrival v2-enroll__arrival--${a.state}`}>{ARRIVAL_LABEL[a.state]}</span>
            </li>
          ))}
        </ul>
      )}
    </Card>
  );

  const codesCard = (
    <Card gap={12} aria-labelledby="v2-enroll-codes" className="v2-enroll__codes">
      <CardHeader
        title="Enrollment codes"
        titleId="v2-enroll-codes"
        actions={
          <Button size="sm" variant="danger" onClick={openStop}>
            Stop all codes
          </Button>
        }
      />
      <span className="v2-enroll__help">
        A code shared further than meant? Stop every code that still works; enrolled devices stay enrolled.
      </span>
      {!RELEASE_BUILD ? (
        <Callout tone="warn" icon={<IconWarning size={16} />}>
          No verified agent release was found when this console was built, so the code expects the debug build of
          the agent. Host a debug agent APK at the Agent address below, or re-run the installer once a release is
          published.
        </Callout>
      ) : null}
      <dl className="v2-enroll__foot">
        <div>
          <dt>Server</dt>
          <dd className="v2-mono">{serverBaseUrl()}</dd>
        </div>
        <div>
          <dt>Agent</dt>
          <dd className="v2-mono">{agentApkUrl()}</dd>
        </div>
        {agentVersion ? (
          <div>
            <dt>Version</dt>
            <dd>{agentVersion}</dd>
          </div>
        ) : null}
      </dl>
    </Card>
  );

  // Devices enrolled with a code from this page show once there is a code, on a server that can list them.
  const showArrivals = since != null && !arrivalsUnsupported;
  const arrivalsShown = showArrivals ? arrivalsCard : null;

  return (
    <>
      <PageHeader title="Enroll a device" subtitle="Set up a new or factory-reset Android device so MDMesh manages it." />
      {/* Two stacks, so the arrivals sit right under the choices however tall the QR code's card is. On phones one
          column, QR first: the person is usually holding the device to scan. */}
      <Grid className="v2-enroll">
        {mobile ? (
          <GridCell className="v2-enroll__stack">
            {enrollCard}
            {chooseCard}
            {arrivalsShown}
            {codesCard}
          </GridCell>
        ) : (
          <>
            <GridCell span={6} className="v2-enroll__stack">
              {chooseCard}
              {arrivalsShown}
            </GridCell>
            <GridCell span={6} className="v2-enroll__stack">
              {enrollCard}
              {codesCard}
            </GridCell>
          </>
        )}
      </Grid>
      <Modal
        open={stopOpen}
        size="sm"
        role="alertdialog"
        title="Stop all enrollment codes?"
        description="Every code that still works stops now: this one, codes you replaced, and codes other admins made, printed or shared ones too. Devices already enrolled stay enrolled. A new code is made for your choices."
        onClose={() => {
          if (!stopping) setStopOpen(false);
        }}
        footer={
          <>
            <Button size="lg" disabled={stopping} onClick={() => setStopOpen(false)}>
              Cancel
            </Button>
            <Button
              size="lg"
              variant="danger-primary"
              pending={stopping}
              pendingLabel="Stopping"
              onClick={() => void stopAll()}
            >
              Stop all codes
            </Button>
          </>
        }
      >
        <Collapse show={!!stopError}>
          {stopError ? (
            <Callout tone="alert" role="alert">
              {stopError}
            </Callout>
          ) : null}
        </Collapse>
      </Modal>
    </>
  );
}
