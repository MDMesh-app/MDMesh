import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  bundleErrorText,
  findCustomerAppByPkg,
  saveApplicationVersion,
  type Application,
  type SaveApplicationVersionRequest,
} from './applications';
import { ApiError } from './client';

afterEach(() => vi.restoreAllMocks());

describe('bundleErrorText', () => {
  it('says what a refused bundle upload means', () => {
    expect(bundleErrorText(new ApiError('error.bundle.tooLarge', 'ERROR', 200))).toBe(
      'The bundle’s APKs unpack to more than 4 GB.',
    );
  });

  it('passes other messages through', () => {
    expect(bundleErrorText(new Error('Network error'))).toBe('Network error');
  });
});

describe('saveApplicationVersion', () => {
  it('sends PUT /private/applications/versions with sha256 and parts preserved', async () => {
    const req: SaveApplicationVersionRequest = {
      applicationId: 42,
      version: '2.1.0',
      versionCode: 21,
      url: 'https://cdn.example/app-2.1.0.apk',
      parts: JSON.stringify([{ url: 'https://mdm.example/p1.apk', sha256: 'a'.repeat(64), name: 'base.apk' }]),
      sha256: 'b'.repeat(64),
    };
    const fetchMock = vi.fn(async (_input: RequestInfo | URL, _init?: RequestInit) =>
      Response.json({ status: 'OK', message: null, data: { id: 99, ...req } }),
    );
    vi.stubGlobal('fetch', fetchMock);

    const saved = await saveApplicationVersion(req);
    expect(saved?.id).toBe(99);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe('/rest/private/applications/versions');
    expect(init?.method).toBe('PUT');
    expect(JSON.parse(String(init?.body))).toEqual(req);
  });

  it('serializes explicit parts: null so single APK updates clear prior split parts', async () => {
    const req: SaveApplicationVersionRequest = {
      applicationId: 42,
      version: '2.2.0',
      versionCode: 22,
      url: 'https://cdn.example/app-2.2.0.apk',
      parts: null,
    };
    const fetchMock = vi.fn(async (_input: RequestInfo | URL, _init?: RequestInit) =>
      Response.json({ status: 'OK', message: null, data: { id: 100, ...req } }),
    );
    vi.stubGlobal('fetch', fetchMock);

    await saveApplicationVersion(req);
    const [, init] = fetchMock.mock.calls[0];
    const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
    expect(Object.prototype.hasOwnProperty.call(body, 'parts')).toBe(true);
    expect(body.parts).toBeNull();
  });

  it('returns null cleanly when updating an existing version by id', async () => {
    const req: SaveApplicationVersionRequest = {
      id: 100,
      applicationId: 42,
      version: '2.2.0',
      versionCode: 22,
      url: 'https://cdn.example/app-2.2.0.apk',
      parts: null,
    };
    const fetchMock = vi.fn(async (_input: RequestInfo | URL, _init?: RequestInit) =>
      Response.json({ status: 'OK', message: null, data: null }),
    );
    vi.stubGlobal('fetch', fetchMock);

    const saved = await saveApplicationVersion(req);
    expect(saved).toBeNull();
  });
});

describe('findCustomerAppByPkg', () => {
  function mockSearch(data: unknown) {
    const fetchMock = vi.fn(async () => Response.json({ status: 'OK', message: null, data }));
    vi.stubGlobal('fetch', fetchMock);
    return fetchMock;
  }

  it('matches only an exact tenant-owned Android app', async () => {
    const apps: Application[] = [
      { id: 1, name: 'Pro', pkg: 'com.acme.scanner.pro', type: 'app' },
      { id: 2, name: 'Common', pkg: 'com.acme.scanner', commonApplication: true, type: 'app' },
      { id: 3, name: 'System', pkg: 'com.acme.scanner', system: true, type: 'app' },
      { id: 4, name: 'Web', pkg: 'com.acme.scanner', type: 'web' },
      { id: 5, name: 'Tenant Scanner', pkg: 'com.acme.scanner', commonApplication: false, system: false },
    ];
    const fetchMock = mockSearch(apps);

    const found = await findCustomerAppByPkg('  com.acme.scanner  ');
    expect(found?.id).toBe(5);
    expect(fetchMock).toHaveBeenCalledWith(
      '/rest/private/applications/search/com.acme.scanner',
      expect.anything(),
    );
  });

  it('returns undefined when only a master commonApplication exists', async () => {
    mockSearch([{ id: 2, name: 'Common', pkg: 'com.acme.scanner', commonApplication: true, type: 'app' }]);
    expect(await findCustomerAppByPkg('com.acme.scanner')).toBeUndefined();
  });

  it('returns undefined without fetching when pkg is blank or server returns non-array', async () => {
    const fetchMock = mockSearch(null);
    expect(await findCustomerAppByPkg('   ')).toBeUndefined();
    expect(fetchMock).not.toHaveBeenCalled();

    expect(await findCustomerAppByPkg('com.acme.scanner')).toBeUndefined();
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});
