// What the Deploy dialog gets for a library app: the version it installs, by the name people read (1.63.6).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { stubApi } from '../test/console';
import { resolveApp } from './apps';

afterEach(() => vi.restoreAllMocks());

const APP = {
  id: 31,
  name: 'Field Notes',
  pkg: 'org.acme.fieldnotes',
  version: '1.62.0',
  versionCode: 120,
  latestVersion: 131,
};

describe('resolveApp', () => {
  it('names the version it installs, not the app’s older one', async () => {
    stubApi((path) =>
      path.endsWith('/applications/31/versions')
        ? [{ id: 131, applicationId: 31, version: '1.63.6', versionCode: 135, url: 'https://cdn.example.com/fn.apk' }]
        : null,
    );
    expect(await resolveApp({ ...APP, url: 'https://cdn.example.com/old.apk' })).toMatchObject({
      versionCode: 135,
      versionName: '1.63.6',
      url: 'https://cdn.example.com/fn.apk',
    });
  });

  it('falls back to the app’s own version name when its versions can’t be read', async () => {
    stubApi(() => null);
    expect(await resolveApp({ ...APP, url: 'https://cdn.example.com/old.apk' })).toMatchObject({
      versionCode: 120,
      versionName: '1.62.0',
    });
  });
});
