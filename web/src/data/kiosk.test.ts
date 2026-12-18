import { describe, expect, it } from 'vitest';
import type { Configuration, ConfigApp } from '../api/configurations';
import { CONFIGURED_KIOSK_COMMAND, configuredKiosk, kioskTheme } from './kiosk';
import type { CommandHistoryItem } from '../api/commands';
import { configuredKioskState, forgetConfiguredKioskIds, kioskWaitsForSetup } from './kiosk';

const IMAGE_SHA256 = 'a'.repeat(64);

const configuration = (extra: Record<string, unknown> = {}): Configuration => ({
  name: 'Managed kiosk',
  kioskMode: true,
  kioskExit: true,
  backgroundColor: '#9141ac',
  ...extra,
});

describe('kioskTheme', () => {
  it('carries the managed image descriptor into the kiosk theme', () => {
    const cfg = configuration({
      backgroundImageFileId: 42,
      backgroundImageUrl: 'https://mdmesh.example/files/background.jpg',
      backgroundImageSha256: IMAGE_SHA256.toUpperCase(),
    });

    expect(kioskTheme(cfg)).toEqual({
      backgroundColor: '#9141ac',
      backgroundImage: {
        url: 'https://mdmesh.example/files/background.jpg',
        sha256: IMAGE_SHA256,
      },
    });
  });

  it('does not pass an unpinned legacy image URL to the agent', () => {
    expect(kioskTheme(configuration({ backgroundImageUrl: 'https://example.test/legacy.jpg' }))).toEqual({
      backgroundColor: '#9141ac',
    });
  });

  it('sends only a managed image: an uploaded file with the SHA-256 the server computed', () => {
    // A digest without the file it belongs to isn't a managed image (the server sets both, or neither).
    expect(kioskTheme(configuration({
      backgroundImageUrl: 'https://example.test/x.jpg',
      backgroundImageSha256: IMAGE_SHA256,
    }))?.backgroundImage).toBeUndefined();
    expect(kioskTheme(configuration({
      backgroundImageFileId: 42,
      backgroundImageUrl: 'https://example.test/x.jpg',
      backgroundImageSha256: 'not-a-digest',
    }))?.backgroundImage).toBeUndefined();
  });

  // Saved while the server was still on http://: the stored address goes out as it is, and the server builds the
  // current one (https:// after a move) as it queues kiosk.enter, as config.apply does. Dropped here, the device would
  // lose the image config.apply gave it.
  it('sends a managed image saved under an http:// server address, for the server to send its current address', () => {
    expect(kioskTheme(configuration({
      backgroundImageFileId: 42,
      backgroundImageUrl: 'http://mdm.local:8080/files/acme/kiosk-0123456789ab-beach.jpg',
      backgroundImageSha256: IMAGE_SHA256,
    }))?.backgroundImage).toEqual({
      url: 'http://mdm.local:8080/files/acme/kiosk-0123456789ab-beach.jpg',
      sha256: IMAGE_SHA256,
    });
  });
});

const command = (type: string, createdAt: number, extra: Partial<CommandHistoryItem> = {}): CommandHistoryItem => ({
  id: createdAt,
  type,
  status: 'done',
  createdAt,
  ...extra,
});

describe('configuredKioskState', () => {
  const state = (
    generation: number | null,
    returnGeneration: number | null,
    history: CommandHistoryItem[] = [],
    kioskActive = true,
    inSync = true,
  ) => configuredKioskState({
    history,
    kioskActive,
    inSync,
    kioskGeneration: generation,
    kioskReturnGeneration: returnGeneration,
  });

  it('recognizes an on-device return at the current server-owned generation', () => {
    expect(state(2, 2, [command('kiosk.exit', 100)])).toBe('active');
  });

  it('keeps Return available after a later kiosk command advances the generation', () => {
    expect(state(3, 2, [command('kiosk.enter', 200)])).toBe('ready');
  });

  it('requires current kiosk telemetry and configuration reconciliation', () => {
    expect(state(2, 2, [], false)).toBe('ready');
    expect(state(2, 2, [], true, false)).toBe('ready');
  });

  it('recognizes a configured kiosk command in any browser, from the history alone', () => {
    expect(state(null, null, [command('kiosk.enter', 200, { configured: true, status: 'delivered' })])).toBe('sending');
    expect(state(null, null, [command('kiosk.enter', 200, { configured: true })])).toBe('active');
  });

  it('leaves Return on offer after a custom kiosk', () => {
    expect(state(null, null, [command('kiosk.enter', 200)])).toBe('ready');
  });

  // A failed config.apply with no kiosk outcome didn't touch the kiosk, so the configured enter before it still counts.
  it('stays active after a configured enter when a later config.apply fails without a kiosk outcome', () => {
    const failed = command('config.apply', 201, { status: 'failed', detail: 'download failed' });
    expect(state(null, null, [command('kiosk.enter', 200, { configured: true }), failed])).toBe('active');
  });
});

describe('kioskWaitsForSetup', () => {
  const outcome = (kiosk: string) => JSON.stringify({ revision: 'r', outcomes: { kiosk } });
  const OLD = outcome('deferred: setup wizard not finished: kiosk enters when it is');

  it('reads the agent’s kioskWaitsFor while the kiosk isn’t running', () => {
    expect(kioskWaitsForSetup({ kioskWaitsFor: 'setupWizard' }, false, outcome('applied'))).toBe(true);
    expect(kioskWaitsForSetup({ kioskWaitsFor: 'setupWizard' }, true, undefined)).toBe(false);
    expect(kioskWaitsForSetup({ kioskWaitsFor: 'setupWizard' }, undefined, undefined)).toBe(false);
  });

  it('reads agent 0.6.2’s deferred kiosk outcome, and no other', () => {
    expect(kioskWaitsForSetup({}, false, OLD)).toBe(true);
    expect(kioskWaitsForSetup({}, true, OLD)).toBe(false);
    expect(kioskWaitsForSetup({}, false, outcome('deferred: something else'))).toBe(false);
  });

  it('leaves the deferred outcome to agents before 0.7.0, which report kioskWaitsFor themselves', () => {
    expect(kioskWaitsForSetup({}, false, OLD, '0.6.2')).toBe(true);
    expect(kioskWaitsForSetup({}, false, OLD, '0.7.0')).toBe(false);
  });

  it('is false with nothing to go on', () => {
    expect(kioskWaitsForSetup({}, false, outcome('applied'))).toBe(false);
    expect(kioskWaitsForSetup({}, false, null)).toBe(false);
    expect(kioskWaitsForSetup({ kioskWaitsFor: 'other' }, false, 'not json')).toBe(false);
  });
});

describe('kioskTheme fit and focal point (protocol 1.10)', () => {
  const base = {
    name: 'k',
    backgroundImageFileId: 7,
    backgroundImageUrl: 'https://mdm.example/files/a.jpg',
    backgroundImageSha256: '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef',
  };
  it('sends them only when not the default, and no focal point with fit', async () => {
    const { kioskTheme } = await import('./kiosk');
    expect(kioskTheme({ ...base })?.backgroundImage).toEqual({ url: base.backgroundImageUrl, sha256: base.backgroundImageSha256 });
    expect(kioskTheme({ ...base, backgroundImageFit: 'fill', backgroundImageFocalX: 0.5, backgroundImageFocalY: 0.5 })?.backgroundImage)
      .toEqual({ url: base.backgroundImageUrl, sha256: base.backgroundImageSha256 });
    expect(kioskTheme({ ...base, backgroundImageFocalX: 0.2, backgroundImageFocalY: 0.9 })?.backgroundImage)
      .toMatchObject({ focalX: 0.2, focalY: 0.9 });
    const fit = kioskTheme({ ...base, backgroundImageFit: 'fit', backgroundImageFocalX: 0.2 })?.backgroundImage;
    expect(fit).toMatchObject({ fit: 'fit' });
    expect(fit?.focalX).toBeUndefined();
  });
});

describe('the configured kiosk', () => {
  it('shows scanned apps even when there are no managed apps', () => {
    const cfg = configuration({ existingKioskApps: { 'com.acme.calendar': 'Calendar' } });
    expect(configuredKiosk(cfg, [])).toMatchObject({
      mode: 'launcher',
      apps: [{ pkg: 'com.acme.calendar', name: 'Calendar' }],
    });
  });

  it('puts the managed main app first and honors managed visibility for duplicate packages', () => {
    const cfg = configuration({
      mainAppId: 11,
      existingKioskApps: {
        'com.acme.calendar': 'Calendar',
        'com.acme.hidden': 'Hidden from scan',
        'com.acme.removed': 'Removed from scan',
        'com.acme.player': 'Player from scan',
      },
    });
    const apps: ConfigApp[] = [
      { id: 1, pkg: 'com.acme.player', name: 'Player', action: 1, usedVersionId: 11 },
      { id: 2, pkg: 'com.acme.hidden', name: 'Hidden', action: 1, showIcon: false },
      { id: 3, pkg: 'com.acme.removed', name: 'Removed', action: 2 },
    ];
    expect(configuredKiosk(cfg, apps)).toMatchObject({
      mode: 'launcher',
      pinPackage: 'com.acme.player',
      apps: [
        { pkg: 'com.acme.player', name: 'Player' },
        { pkg: 'com.acme.calendar', name: 'Calendar' },
      ],
    });
  });

  it('is only what the dialogs show: the server builds the kiosk and its PIN for each device', () => {
    const cfg = {
      id: 3, name: 'Lobby', kioskMode: true, kioskExit: true, kioskLockVolume: true, kioskHome: true, password: '4931',
      mainAppId: 11,
    } as Configuration;
    const apps = [{ id: 1, name: 'Player', pkg: 'com.acme.player', action: 1, usedVersionId: 11 }] as ConfigApp[];
    expect(configuredKiosk(cfg, apps)).toEqual({
      mode: 'single',
      pinPackage: 'com.acme.player',
      exitMode: 'visible',
      hasPin: true,
      lockVolume: true,
      apps: [{ pkg: 'com.acme.player', name: 'Player' }],
      mainAppLeftOut: false,
    });
    expect(configuredKiosk({ ...cfg, password: '' }, apps)?.hasPin).toBe(false);
    expect(JSON.parse(CONFIGURED_KIOSK_COMMAND)).toEqual({ configured: true });
  });
});

describe('forgetConfiguredKioskIds', () => {
  it('removes the command ids 0.6 kept per device, and nothing else', () => {
    localStorage.setItem('mdm.kiosk.configured.WH-1', '[41]');
    localStorage.setItem('mdm.kiosk.configured.WH-2', '[7]');
    localStorage.setItem('mdm.icon.com.acme@1', 'data:');
    forgetConfiguredKioskIds();
    expect(localStorage.getItem('mdm.kiosk.configured.WH-1')).toBeNull();
    expect(localStorage.getItem('mdm.kiosk.configured.WH-2')).toBeNull();
    expect(localStorage.getItem('mdm.icon.com.acme@1')).toBe('data:');
    localStorage.clear();
  });
});
