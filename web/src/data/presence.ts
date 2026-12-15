// Device presence: online when its last check-in is recent.

import { defineMessages, type IntlShape, type NoMessageValues } from 'react-intl';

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

const notConnectedMessages = defineMessages<{ title: { number: string } } & Record<Body, NoMessageValues>>({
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
});

/**
 * The warn toast after a wake (forceSync) that found no live connection, in the same words on every page: the sync,
 * or the command just queued, waits for the device's next check-in. A device can look online and still have none:
 * in Battery-saver ([powerMode] 'adaptive', the agent's default) it connects only while its screen is on or it's
 * charging (#373), so the toast says so.
 */
export function notConnected(
  intl: IntlShape,
  number: string,
  after: 'sync' | 'command',
  powerMode?: string,
): [title: string, body: string] {
  const saver = powerMode === 'adaptive';
  const body: Body = after === 'sync' ? (saver ? 'syncSaver' : 'sync') : saver ? 'commandSaver' : 'command';
  return [intl.formatMessage(notConnectedMessages.title, { number }), intl.formatMessage(notConnectedMessages[body])];
}
