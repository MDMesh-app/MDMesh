// Enroll: the QR code carries the chosen configuration's Extra QR parameters, and the Setup fact sums up what they
// add to it and says which entries stay out of it. On a phone the code comes first, without step numbers.
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';
import { MOBILE_QUERY } from '../ui/useMediaQuery';
import { chooseOption } from '../test/select';

// The code's content as text, and every content the page ever drew.
const drawn: string[] = [];
vi.mock('../ui/QrCode', () => ({
  QrCode: ({ text }: { text: string }) => {
    drawn.push(text);
    return <pre data-testid="qr">{text}</pre>;
  },
}));

const LOAD = { timeout: 10_000 };
const P = 'android.app.extra.';
const LOCALE = `${P}PROVISIONING_LOCALE`;
const BUNDLE = `${P}PROVISIONING_ADMIN_EXTRAS_BUNDLE`;

type Served = { id: number; name: string; qrParameters: string | null };
const club = (entries: Record<string, unknown> | string | null): Served => ({
  id: 5,
  name: 'Club',
  qrParameters: entries === null || typeof entries === 'string' ? entries : JSON.stringify(entries),
});

/** Serves these configurations (null: the list fails), and tokens named after the configuration they are for. */
function serve(configs: Served[] | null) {
  stubApi((path: string, init?: RequestInit): unknown => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/configurations/search') {
      if (!configs) throw new Error('down');
      return configs;
    }
    if (p === '/agent/v1/token' && init?.method === 'POST') {
      const asked = JSON.parse(String(init.body ?? '{}')) as { configurationId?: number };
      return { token: `tok-${asked.configurationId ?? 'default'}`, expiresAt: Date.now() + 3600_000 };
    }
    return null;
  });
  drawn.length = 0;
  renderInConsole(<AppRoutes />, { path: '/enroll' });
}

const page = async () => within(await screen.findByRole('main', undefined, LOAD));

async function choose(name: string) {
  const main = await page();
  const select = await main.findByRole('combobox', { name: 'Configuration' }, LOAD);
  await waitFor(() => chooseOption(select, name), LOAD);
}

/** The Setup fact's text, once it matches. */
async function setupFact(expected: RegExp): Promise<string> {
  const main = await page();
  let text = '';
  await waitFor(() => {
    const label = main.getAllByText('Setup').find((el) => el.tagName !== 'OPTION');
    text = label?.parentElement?.textContent ?? '';
    expect(text).toMatch(expected);
  }, LOAD);
  return text;
}

/** The code on the page, read back, once it carries this token. */
async function code(token: string): Promise<Record<string, unknown>> {
  let payload: Record<string, unknown> = {};
  await waitFor(() => {
    payload = JSON.parse(screen.getAllByTestId('qr')[0].textContent ?? '{}');
    expect((payload[BUNDLE] as Record<string, unknown>)['com.mdmesh.ENROLL_TOKEN']).toBe(token);
  }, LOAD);
  return payload;
}

describe('Enroll: the code carries the Extra QR parameters', () => {
  it('adds the entries that go in, and none of the others', async () => {
    serve([
      club({
        [LOCALE]: 'fr_FR',
        [`${P}PROVISIONING_FUTURE`]: true,
        [`${P}PROVISIONING_WIFI_SSID`]: 'other',
        [`${P}PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME`]: 'evil/.Admin',
        'x.y': 1,
      }),
    ]);
    await choose('Club');
    await setupFact(/fr_FR/);
    const payload = await code('tok-5');
    expect(payload[LOCALE]).toBe('fr_FR');
    expect(payload[`${P}PROVISIONING_FUTURE`]).toBe(true);
    expect(payload[`${P}PROVISIONING_WIFI_SSID`]).toBeUndefined();
    expect(payload[`${P}PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME`]).not.toBe('evil/.Admin');
    expect(payload['x.y']).toBeUndefined();
    await settled();
  });

  it('never draws a code made for one configuration with the entries of another', async () => {
    serve([club({ [LOCALE]: 'fr_FR' }), { id: 6, name: 'Depot', qrParameters: JSON.stringify({ [LOCALE]: 'de_DE' }) }]);
    await choose('Club');
    expect((await code('tok-5'))[LOCALE]).toBe('fr_FR');
    await choose('Depot');
    expect((await code('tok-6'))[LOCALE]).toBe('de_DE');
    await settled();
    // Every code drawn on the way: a token goes only with the entries of the configuration it was made for.
    const pairs = drawn.map((text) => {
      const p = JSON.parse(text);
      return `${p[BUNDLE]['com.mdmesh.ENROLL_TOKEN']} ${p[LOCALE] ?? 'none'}`;
    });
    expect(pairs).toEqual(expect.arrayContaining(['tok-5 fr_FR', 'tok-6 de_DE']));
    expect(pairs.filter((pair) => !['tok-default none', 'tok-5 fr_FR', 'tok-6 de_DE'].includes(pair))).toEqual([]);
  });
});

describe('Enroll: the Setup fact', () => {
  it('sums up the entries the code carries, and counts the ones MDMesh does not check', async () => {
    serve([club({ [LOCALE]: 'fr_FR', [`${P}PROVISIONING_TIME_ZONE`]: 'Europe/Paris', [`${P}PROVISIONING_USE_MOBILE_DATA`]: true, [`${P}PROVISIONING_FUTURE`]: true })]);
    await choose('Club');
    expect(await setupFact(/fr_FR/)).toMatch(/Setup\s*fr_FR · Europe\/Paris · mobile data · 1 other entry \(1 not checked by MDMesh\)$/);
    await settled();
  });

  it('counts an entry it does not name without calling it unchecked', async () => {
    serve([club({ [`${P}PROVISIONING_SKIP_EDUCATION_SCREENS`]: true, [`${P}PROVISIONING_ALLOW_OFFLINE`]: true })]);
    await choose('Club');
    expect(await setupFact(/other/)).toMatch(/Setup\s*2 other entries$/);
    await settled();
  });

  it('says how many entries stay out of the code, Wi-Fi apart', async () => {
    serve([club({ [LOCALE]: 'fr_FR', [`${P}PROVISIONING_WIFI_SSID`]: 'other', 'x.y': 1 })]);
    await choose('Club');
    await setupFact(/fr_FR · 1 Wi-Fi entry left out: .* · 1 entry left out: not a provisioning entry's name, or a value the entry doesn't take$/);
    await settled();
  });

  it('says how many protected entries it left out', async () => {
    serve([club({ [LOCALE]: 'fr_FR', [BUNDLE]: {}, [`${P}PROVISIONING_ROLE_HOLDER_PACKAGE_DOWNLOAD_LOCATION`]: 'https://example.org/x.apk' })]);
    await choose('Club');
    await setupFact(/fr_FR \(2 protected left out\)$/);
    await settled();
  });

  it('says why nothing is added while the entries are not one JSON object', async () => {
    serve([club(`"${LOCALE}": fr_FR`)]);
    await choose('Club');
    await setupFact(/Nothing added \(Extra QR parameters left out: they are not one JSON object\)$/);
    await settled();
  });

  it('says nothing is added for a configuration without entries', async () => {
    serve([club(null)]);
    await choose('Club');
    await setupFact(/Setup\s*Nothing added$/);
    await settled();
  });

  it('asks for a configuration while the server default is used', async () => {
    serve([club({ [LOCALE]: 'fr_FR' })]);
    await setupFact(/Not added: choose a configuration to add its setup entries/);
    await settled();
  });

  it('says it is loading the configurations until they are there', async () => {
    let release = () => {};
    const held = new Promise<void>((r) => (release = r));
    const fetch = stubApi();
    fetch.mockImplementation(async (input) => {
      const p = new URL(String(input), 'http://console').pathname.replace('/rest/private', '');
      if (p === '/configurations/search') await held;
      const data = p === '/configurations/search' ? [club({ [LOCALE]: 'fr_FR' })] : p === '/agent/v1/token' ? { token: 'tok', expiresAt: Date.now() + 3600_000 } : null;
      return new Response(JSON.stringify({ status: 'OK', message: null, data }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    });
    renderInConsole(<AppRoutes />, { path: '/enroll' });
    expect(await setupFact(/Loading the configurations…/)).not.toMatch(/Not added/);
    release();
    await setupFact(/Not added: choose a configuration/);
    await settled();
  });

  it('names a hidden network only when the code joins the Wi-Fi of this page', async () => {
    const HIDDEN = `${P}PROVISIONING_WIFI_HIDDEN`;
    serve([club({ [HIDDEN]: true })]);
    await choose('Club');
    expect(await setupFact(/Wi-Fi/)).toMatch(/Setup\s*1 Wi-Fi entry left out/);
    expect((await code('tok-5'))[HIDDEN]).toBeUndefined();
    const main = await page();
    fireEvent.click(main.getByRole('switch', { name: 'Join Wi-Fi during setup' }));
    fireEvent.change(await main.findByLabelText('Network name'), { target: { value: 'club' } });
    fireEvent.change(main.getByLabelText('Wi-Fi password'), { target: { value: 'correct horse' } });
    expect(await setupFact(/hidden Wi-Fi/)).toMatch(/Setup\s*hidden Wi-Fi$/);
    await waitFor(async () => expect((await code('tok-5'))[HIDDEN]).toBe(true), LOAD);
    await settled();
  });

  it('says the configurations did not load, not to choose one', async () => {
    serve(null);
    await setupFact(/Not added: the configurations didn't load/);
    await settled();
  });

  it('is about the code: the Token tab does not show it', async () => {
    serve([club({ [LOCALE]: 'fr_FR' })]);
    await choose('Club');
    await setupFact(/fr_FR/);
    const main = await page();
    fireEvent.click(main.getByRole('tab', { name: /Token/ }));
    await waitFor(() => expect(main.queryAllByText('Setup').filter((el) => el.tagName !== 'OPTION')).toHaveLength(0), LOAD);
    expect(main.getByText('Configuration', { selector: 'dt, .v2-kv__label, span, div' })).toBeTruthy();
    await settled();
  });
});

describe('Enroll: the Wi-Fi of this page', () => {
  const SSID = `${P}PROVISIONING_WIFI_SSID`;

  it('keeps what was typed while Wi-Fi is off, and leaves it out of the code until it is on again', async () => {
    serve([club({})]);
    await choose('Club');
    const main = await page();
    const wifi = main.getByRole('switch', { name: 'Join Wi-Fi during setup' });
    fireEvent.click(wifi);
    fireEvent.change(await main.findByLabelText('Network name'), { target: { value: 'club' } });
    fireEvent.change(main.getByLabelText('Wi-Fi password'), { target: { value: 'correct horse' } });
    await waitFor(async () => expect((await code('tok-5'))[SSID]).toBe('club'), LOAD);

    fireEvent.click(wifi);
    await waitFor(async () => expect((await code('tok-5'))[SSID]).toBeUndefined(), LOAD);
    expect(main.queryByRole('textbox', { name: 'Network name' })).toBeNull();

    fireEvent.click(wifi);
    expect((main.getByLabelText('Network name') as HTMLInputElement).value).toBe('club');
    expect((main.getByLabelText('Wi-Fi password') as HTMLInputElement).value).toBe('correct horse');
    await waitFor(async () => expect((await code('tok-5'))[SSID]).toBe('club'), LOAD);
    await settled();
  });

  it('says under the card title, while Wi-Fi is on, that changes only affect this code', async () => {
    serve([]);
    const main = await page();
    const head = () => main.getByText('Choose what the device gets').closest('.v2-cardhead')!;
    await waitFor(() => expect(head()).toBeTruthy(), LOAD);
    expect(head().textContent).not.toMatch(/only affect this code/);
    fireEvent.click(main.getByRole('switch', { name: 'Join Wi-Fi during setup' }));
    expect(head().textContent).toMatch(/only affect this code/);
    await settled();
  });
});

describe('Enroll: the layout', () => {
  it('puts the choices in one stack and the code with the codes list in the other, so neither waits on the other’s height', async () => {
    serve([]);
    const main = await page();
    await main.findByRole('heading', { name: 'Enroll the device' }, LOAD);
    const cell = (title: string) => main.getByRole('heading', { name: title }).closest('.v2-enroll__stack');
    expect(cell('Enroll the device')).toBe(cell('Enrollment codes'));
    expect(cell('Choose what the device gets')).not.toBe(cell('Enroll the device'));
    await settled();
  });
});

describe('Enroll on a phone', () => {
  const titles = () => Array.from(document.querySelectorAll('.v2-cardhead')).map((h) => h.textContent);

  it('numbers the steps where they read 1 then 2, and drops the numbers where the code comes first', async () => {
    serve([]);
    await (await page()).findByRole('heading', { name: 'Enroll the device' });
    expect(titles().slice(0, 2)).toEqual([
      expect.stringMatching(/^Step 1 of 2\s*Choose/),
      expect.stringMatching(/^Step 2 of 2\s*Enroll/),
    ]);
    cleanup();

    vi.spyOn(window, 'matchMedia').mockImplementation(
      (q: string) => ({ matches: q === MOBILE_QUERY, media: q, addEventListener() {}, removeEventListener() {} }) as unknown as MediaQueryList,
    );
    serve([]);
    await (await page()).findByRole('heading', { name: 'Enroll the device' });
    expect(titles()[0]).toMatch(/^Enroll the device/);
    expect(titles().join(' ')).not.toMatch(/Step \d/);
    await settled();
  });
});
