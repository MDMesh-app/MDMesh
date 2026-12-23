import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { useState } from 'react';
import { Route, Routes } from 'react-router';
import { describe, expect, it } from 'vitest';
import { renderInConsole, role, settled, stubApi } from '../../test/console';
import { ConfigEditorPage } from '../ConfigEditorPage';
import { ExistingKioskApps } from './ExistingKioskApps';

describe('existing kiosk apps', () => {
  it.each([true, false])('adds from saved scans with edit_devices=%s', async (canScan) => {
    const meet = 'com.google.android.apps.tachyon';
    const fetch = stubApi((url) => {
      if (url.endsWith('/devices/search')) {
        return { devices: { items: [{ id: 9, number: 'nord', configurationId: 2, description: 'Nord' }], totalItemsCount: 1 } };
      }
      if (url.includes('/devices/nord/commands?')) {
        return [{ type: 'apps.scan', status: 'done', completedAt: 1, detail: JSON.stringify({ apps: [
          { pkg: meet, label: 'Meet', launchable: true },
          { pkg: 'com.example.background', label: 'Background only', launchable: false },
        ] }) }];
      }
      return null;
    });
    function Editor() {
      const [selected, setSelected] = useState<Record<string, string>>({});
      return <ExistingKioskApps configurationId={2} selected={selected}
        managedPackages={new Set(['com.google.android.apps.meetings'])} readOnly={false} onChange={setSelected} />;
    }
    renderInConsole(<Editor />, { user: role(16, canScan ? ['configurations', 'edit_devices'] : ['configurations']) });

    fireEvent.click(screen.getByRole('button', { name: 'Add from device scan' }));
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText(meet)).toBeTruthy();
    expect(within(dialog).queryByText('Background only')).toBeNull();
    const scanButton = within(dialog).getByRole<HTMLButtonElement>('button', { name: 'Scan now' });
    expect(scanButton.disabled).toBe(!canScan);
    if (!canScan) expect(within(dialog).getByText(/need permission to edit devices/)).toBeTruthy();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Add Meet to kiosk' }));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Done' }));

    expect(await screen.findByText(meet)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Remove Meet from kiosk' }));
    expect(screen.queryByText(meet)).toBeNull();
    const deviceSearch = fetch.mock.calls.find(([url]) => String(url).endsWith('/devices/search'));
    expect(JSON.parse(String(deviceSearch?.[1]?.body))).toMatchObject({ configurationId: 2 });
    expect(fetch.mock.calls.some(([url, request]) => String(url).includes('/commands') && request?.method === 'POST')).toBe(false);
    await settled();
  });

  const meet = 'com.google.android.apps.tachyon';
  const meetSelection = { [meet]: 'Meet' };

  it.each([
    { scenario: 'adds a selection', initial: null, add: true, remove: false, expected: meetSelection },
    { scenario: 'omits an undone edit', initial: null, add: true, remove: true, expected: undefined },
    { scenario: 'omits an unchanged empty selection', initial: {}, add: false, remove: false, expected: undefined },
    { scenario: 'omits an unchanged non-empty selection', initial: meetSelection, add: false, remove: false, expected: undefined },
    { scenario: 'sends an empty map for an intentional clear', initial: meetSelection, add: false, remove: true, expected: {} },
  ])('$scenario when saving the configuration', async ({ initial, add, remove, expected }) => {
    const fetch = stubApi((url, request) => {
      if (url.endsWith('/private/configurations/2')) return { id: 2, name: 'Addison', kioskMode: true, existingKioskApps: initial };
      if (url.endsWith('/private/configurations/applications/2')) return [];
      if (url.endsWith('/devices/search')) {
        return { devices: { items: [{ id: 9, number: 'nord', configurationId: 2 }], totalItemsCount: 1 } };
      }
      if (url.includes('/devices/nord/commands?')) {
        return [{ type: 'apps.scan', status: 'done', completedAt: 1,
          detail: JSON.stringify({ apps: [{ pkg: meet, label: 'Meet', launchable: true }] }) }];
      }
      if (request?.method === 'PUT') return JSON.parse(String(request.body));
      return [];
    });
    renderInConsole(
      <Routes>
        <Route path="/configurations/:id" element={<ConfigEditorPage />} />
        <Route path="/configurations" element={<p>Configuration list</p>} />
      </Routes>,
      { path: '/configurations/2' },
    );
    if (add) {
      fireEvent.click(await screen.findByRole('button', { name: 'Add from device scan' }));
      const picker = await screen.findByRole('dialog');
      fireEvent.click(await within(picker).findByRole('button', { name: 'Add Meet to kiosk' }));
      fireEvent.click(within(picker).getByRole('button', { name: 'Done' }));
      const sections = screen.getByRole('navigation', { name: 'Sections' });
      expect(within(sections).getByRole('link', { name: /^Apps\s*1 changed$/ })).toBeTruthy();
    }
    if (remove) fireEvent.click(await screen.findByRole('button', { name: 'Remove Meet from kiosk' }));
    fireEvent.change(await screen.findByDisplayValue('Addison'), { target: { value: 'Addison renamed' } });
    const saveButton = screen.getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveButton.disabled).toBe(false));
    fireEvent.click(saveButton);
    const confirm = screen.queryByRole('dialog');
    if (confirm) fireEvent.click(within(confirm).getByRole('button', { name: 'Save and apply' }));
    await waitFor(() => {
      const save = fetch.mock.calls.find(([url, request]) =>
        String(url).endsWith('/private/configurations') && request?.method === 'PUT');
      expect(save).toBeDefined();
      const payload = JSON.parse(String(save?.[1]?.body));
      expect(payload.name).toBe('Addison renamed');
      if (expected === undefined) expect(payload).not.toHaveProperty('existingKioskApps');
      else expect(payload.existingKioskApps).toEqual(expected);
    });
    await settled();
  });
});
