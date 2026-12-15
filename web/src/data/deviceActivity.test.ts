import { createIntl } from 'react-intl';
import { describe, expect, it } from 'vitest';
import type { CommandHistoryItem } from '../api/commands';
import { EVENT_LABELS, EVENT_VERBS, commandBy, commandDetail, eventDetail, eventLabel, eventLabelMessages } from './deviceActivity';

const intl = createIntl({ locale: 'en' });
const cmd = (c: Partial<CommandHistoryItem> & { id: number | string; type: string }): CommandHistoryItem => ({ status: 'done', ...c });
const commands = [
  cmd({ id: 1234, type: 'device.lock' }),
  cmd({ id: 1300, type: 'app.install', status: 'failed', subject: 'com.acme.scan', detail: 'checksum mismatch' }),
  cmd({ id: 1301, type: 'x.custom' }),
  cmd({ id: 1302, type: 'config.sync' }),
];

describe('eventDetail: commandResult', () => {
  it('names the command and its result, not "1234:done"', () => {
    expect(eventDetail(intl, { type: 'commandResult', detail: '1234:done' }, { commands })).toBe('Lock: done');
  });

  it('adds the package and the failure reason when the result is the command’s final one', () => {
    expect(eventDetail(intl, { type: 'commandResult', detail: '1300:failed' }, { commands })).toBe(
      'Install app: failed · com.acme.scan · checksum mismatch',
    );
  });

  it('leaves the final detail off an earlier step of the same command', () => {
    expect(eventDetail(intl, { type: 'commandResult', detail: '1300:accepted' }, { commands })).toBe(
      'Install app: running · com.acme.scan',
    );
  });

  it('says the step in words', () => {
    expect(eventDetail(intl, { type: 'commandResult', detail: '1234:unsupported' }, { commands })).toBe('Lock: not supported');
    expect(eventDetail(intl, { type: 'commandResult', detail: '1234:expired' }, { commands })).toBe('Lock: expired');
  });

  it('names a command the console has no name for by its type', () => {
    expect(eventDetail(intl, { type: 'commandResult', detail: '1301:done' }, { commands })).toBe('x.custom: done');
    expect(eventDetail(intl, { type: 'commandResult', detail: '1302:done' }, { commands })).toBe('Sync configuration: done');
  });

  it('without the command in the history: its number and the result', () => {
    expect(eventDetail(intl, { type: 'commandResult', detail: '99:done' }, { commands })).toBe('Command #99: done');
    expect(eventDetail(intl, { type: 'commandResult', detail: '99:failed' })).toBe('Command #99: failed');
  });

  it('keeps a detail it can’t parse as it is', () => {
    expect(eventDetail(intl, { type: 'commandResult', detail: 'odd text' }, { commands })).toBe('odd text');
    expect(eventDetail(intl, { type: 'commandResult', detail: null })).toBeUndefined();
  });
});

describe('commandDetail: app access outcomes', () => {
  const applied = (outcomes: Record<string, string>) =>
    cmd({ id: 7, type: 'config.apply', detail: JSON.stringify({ outcomes }) });

  it('names a failed app access rule by its package', () => {
    const c = applied({ 'appAccess.com.example.a': 'failed: package manager died', 'kiosk': 'applied' });
    expect(commandDetail(intl, c)).toBe('App access: com.example.a: package manager died');
  });

  it('counts an app that is not installed or refused as not supported, not as a failure', () => {
    const c = applied({ 'appAccess.com.example.a': 'not-installed', 'appAccess.com.example.b': 'refused: no' });
    expect(commandDetail(intl, c)).not.toContain('failed');
  });
});

describe('eventDetail: device events', () => {
  it('app installs and removals: the library name, else the package', () => {
    const appNames = { 'com.acme.scan': 'Scanner' };
    expect(eventDetail(intl, { type: 'appInstalled', detail: 'com.acme.scan' }, { appNames })).toBe('Scanner');
    expect(eventDetail(intl, { type: 'appUninstalled', detail: ' com.other ' }, { appNames })).toBe('com.other');
  });

  it('network and low battery: the detail when the agent sends one, else nothing', () => {
    expect(eventDetail(intl, { type: 'connectivityChange', detail: 'Wi-Fi' })).toBe('Wi-Fi');
    expect(eventDetail(intl, { type: 'lowBattery', detail: '14%' })).toBe('14%');
    expect(eventDetail(intl, { type: 'connectivityChange', detail: null })).toBeUndefined();
    expect(eventDetail(intl, { type: 'lowBattery', detail: '  ' })).toBeUndefined();
  });

  it('kiosk exit and return: says where it happened in words', () => {
    expect(eventDetail(intl, { type: 'kioskExit', detail: 'exited on-device' })).toBe('With the exit PIN, on the device');
    expect(eventDetail(intl, { type: 'kioskReturn', detail: 'returned on-device' })).toBe('From the device');
  });

  it('anything else: the agent’s detail', () => {
    expect(eventDetail(intl, { type: 'kioskPinLockout', detail: '5 wrong exit PINs; exit locked for 5 min' })).toBe(
      '5 wrong exit PINs; exit locked for 5 min',
    );
    expect(eventDetail(intl, { type: 'somethingNew', detail: 'x' })).toBe('x');
    expect(eventDetail(intl, { type: 'boot' })).toBeUndefined();
  });
});

describe('event labels and verbs', () => {
  it('cover the kiosk exit and return', () => {
    expect(EVENT_LABELS.kioskExit).toBe('Left kiosk mode');
    expect(EVENT_LABELS.kioskReturn).toBe('Returned to kiosk mode');
    expect(EVENT_VERBS.kioskExit).toBe('left kiosk mode');
    expect(EVENT_VERBS.kioskReturn).toBe('returned to kiosk mode');
  });

  it('label an event from its message, its plain label or its raw type', () => {
    expect(eventLabel(intl, 'appsNotHidden')).toBe('Apps not hidden at enrollment');
    expect(eventLabel(intl, 'boot')).toBe('Booted');
    expect(eventLabel(intl, 'somethingNew')).toBe('somethingNew');
  });

  it('give every labelled event a verb, and the other way round', () => {
    expect(Object.keys(EVENT_VERBS).sort()).toEqual([...Object.keys(EVENT_LABELS), ...Object.keys(eventLabelMessages)].sort());
  });
});

describe('commandBy', () => {
  it('names the person, and the account they signed in as', () => {
    expect(commandBy(cmd({ id: 1, type: 'device.lock', origin: 'user', createdByLogin: 'bob' }))).toEqual({
      kind: 'person',
      login: 'bob',
      as: undefined,
    });
    expect(
      commandBy(cmd({ id: 1, type: 'device.lock', origin: 'user', createdByLogin: 'bob', createdAs: 'alice' })),
    ).toEqual({ kind: 'person', login: 'bob', as: 'alice' });
  });

  it('says support with the account it signed in as', () => {
    expect(commandBy(cmd({ id: 1, type: 'device.lock', origin: 'support', createdAs: 'alice' }))).toEqual({
      kind: 'support',
      as: 'alice',
    });
  });

  it('says only "a user" when the server sends no login', () => {
    expect(commandBy(cmd({ id: 1, type: 'device.lock', origin: 'user' }))).toEqual({ kind: 'user' });
  });

  it('tells the server apart from rows from before who was recorded', () => {
    expect(commandBy(cmd({ id: 1, type: 'config.apply', origin: 'server' }))).toEqual({ kind: 'server' });
    expect(commandBy(cmd({ id: 1, type: 'config.apply' }))).toEqual({ kind: 'unrecorded' });
  });
});
