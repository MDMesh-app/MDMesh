// Device presence: online when its last check-in is recent.

import { defineMessages, type IntlShape, type NoMessageValues } from 'react-intl';
import { EPHEMERAL_COMMAND_TTL_MS, isEphemeralCommandType } from '../api/commands';

/**
 * Online if the last check-in is within this window (ms): offline after 30 minutes with nothing, about three
 * heartbeats. The agent checks in on a 10-minute heartbeat, which Doze can hold back, with a 15-minute WorkManager
 * check-in as the fallback, so a healthy device doesn't flicker offline (#185).
 */
export const ONLINE_WINDOW_MS = 30 * 60 * 1000;

export function isOnline(lastUpdate?: number, now: number = Date.now()): boolean {
  if (!lastUpdate) return false;
  return now - lastUpdate <= ONLINE_WINDOW_MS;
}

type Body = 'sync' | 'command' | 'syncSaver' | 'commandSaver';

interface QuietHint {
  quietFrom?: number | null;
  quietUntil?: number | null;
}

export interface NotConnectedCommandInfo {
  type?: string;
  expiresAt?: number;
}

const notConnectedMessages = defineMessages<
  {
    title: { number: string };
    syncQuiet: { time: string };
    commandQuiet: { time: string };
    commandQuietExpires: { time: string };
    commandQuietAppInstall: { time: string };
  } & Record<Body, NoMessageValues>
>({
  title: { id: 'device.connection.notConnected', defaultMessage: '{number} isn’t connected right now' },
  sync: { id: 'device.connection.syncsNext', defaultMessage: 'It syncs at its next check-in.' },
  command: { id: 'device.connection.commandNext', defaultMessage: 'It gets the command at its next check-in.' },
  syncSaver: {
    id: 'device.connection.syncsNextBatterySaver',
    defaultMessage:
      'Its connection is set to Battery-saver: it connects only while its screen is on or it’s charging. It syncs at its next check-in, usually within 10 minutes. Always-on keeps it reachable.',
  },
  commandSaver: {
    id: 'device.connection.commandNextBatterySaver',
    defaultMessage:
      'Its connection is set to Battery-saver: it connects only while its screen is on or it’s charging. It gets the command at its next check-in, usually within 10 minutes. Always-on keeps it reachable.',
  },
  syncQuiet: {
    id: 'device.connection.syncsNextQuiet',
    defaultMessage:
      'It is outside its connectivity schedule. It will sync when its window opens around {time}, or at its next safety check-in.',
  },
  commandQuiet: {
    id: 'device.connection.commandNextQuiet',
    defaultMessage:
      'It is outside its connectivity schedule. It will pick up the command when its window opens around {time}, or at its next safety check-in.',
  },
  commandQuietExpires: {
    id: 'device.connection.commandExpiresQuiet',
    defaultMessage:
      'It is outside its connectivity schedule. This command expires after 60 minutes, before the window opens around {time}, unless the device runs a safety check-in first.',
  },
  commandQuietAppInstall: {
    id: 'device.connection.appInstallQuiet',
    defaultMessage:
      'It is outside its connectivity schedule. App installs wait until its window opens around {time} (quiet-hours safety check-ins skip app installs).',
  },
});

function formatOpeningTimeLocal(intl: IntlShape, quietUntil: number, now: number): string {
  const openDate = new Date(quietUntil);
  const nowDate = new Date(now);
  const sameDay =
    openDate.getFullYear() === nowDate.getFullYear() &&
    openDate.getMonth() === nowDate.getMonth() &&
    openDate.getDate() === nowDate.getDate();
  return sameDay
    ? intl.formatTime(openDate, { hour: 'numeric', minute: '2-digit' })
    : intl.formatDate(openDate, { weekday: 'short', hour: 'numeric', minute: '2-digit' });
}

/**
 * The warn toast after a wake (forceSync) that found no live connection, in the same words on every page: the sync,
 * or the command just queued, waits for the device's next check-in. When the device is outside its connectivity
 * schedule, say when its window opens — or, for 60-minute ephemeral commands that expire before opening, warn that
 * the command expires before the window opens unless a safety check-in happens first.
 */
export function notConnected(
  intl: IntlShape,
  number: string,
  after: 'sync' | 'command',
  powerMode?: string,
  quiet?: QuietHint | null,
  now: number = Date.now(),
  command?: NotConnectedCommandInfo,
): [title: string, body: string] {
  const title = intl.formatMessage(notConnectedMessages.title, { number });
  const quietActive =
    quiet != null &&
    typeof quiet.quietFrom === 'number' &&
    Number.isFinite(quiet.quietFrom) &&
    typeof quiet.quietUntil === 'number' &&
    Number.isFinite(quiet.quietUntil) &&
    quiet.quietUntil > quiet.quietFrom &&
    now >= quiet.quietFrom &&
    now < quiet.quietUntil;
  if (quietActive) {
    const quietUntil = quiet!.quietUntil as number;
    const time = formatOpeningTimeLocal(intl, quietUntil, now);
    if (after === 'command') {
      const expiresBeforeOpening =
        (typeof command?.expiresAt === 'number' && Number.isFinite(command.expiresAt) && command.expiresAt < quietUntil) ||
        (Boolean(command?.type && isEphemeralCommandType(command.type)) && now + EPHEMERAL_COMMAND_TTL_MS < quietUntil);
      if (expiresBeforeOpening) {
        return [title, intl.formatMessage(notConnectedMessages.commandQuietExpires, { time })];
      }
      if (command?.type === 'app.install') {
        return [title, intl.formatMessage(notConnectedMessages.commandQuietAppInstall, { time })];
      }
      return [title, intl.formatMessage(notConnectedMessages.commandQuiet, { time })];
    }
    return [title, intl.formatMessage(notConnectedMessages.syncQuiet, { time })];
  }
  const saver = powerMode === 'adaptive';
  const body: Body = after === 'sync' ? (saver ? 'syncSaver' : 'sync') : saver ? 'commandSaver' : 'command';
  return [title, intl.formatMessage(notConnectedMessages[body])];
}
