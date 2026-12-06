import { fireEvent, screen, within } from '@testing-library/react';
import { expect, it } from 'vitest';
import { renderInConsole, settled, stubApi } from '../../test/console';
import { DeviceGroupMembershipModal } from '../DeviceGroupMembershipModal';
import { DeviceGroupsSection } from './DeviceGroupsSection';

const DEFAULT = { id: 1, name: 'Charlie Devices', enrollmentDefault: true };
const EXTRA = { id: 2, name: 'Spare phones' };

it('labels and protects the enrollment group and lets an admin add another group', async () => {
  let groups = [DEFAULT];
  const fetch = stubApi((path, init) => {
    if (path.endsWith('/groups/search')) return groups;
    if (path.endsWith('/groups') && init?.method === 'PUT') {
      groups = [...groups, { ...EXTRA, ...JSON.parse(String(init.body)) }];
    }
    return null;
  });
  renderInConsole(<DeviceGroupsSection id="groups" />);

  await screen.findByText('Enrollment default');
  expect(screen.queryByRole('button', { name: 'Delete Charlie Devices' })).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'New group' }));
  const dialog = within(await screen.findByRole('dialog'));
  fireEvent.change(dialog.getByRole('textbox', { name: 'Group name' }), { target: { value: 'Spare phones' } });
  fireEvent.click(dialog.getByRole('button', { name: 'Save group' }));

  await screen.findByRole('button', { name: 'Delete Spare phones' });
  expect(fetch.mock.calls.some(([path, init]) => String(path).endsWith('/groups') &&
    init?.method === 'PUT' && init.body === JSON.stringify({ name: 'Spare phones' }))).toBe(true);
  await settled();
});

it('sends the selected devices and chosen group to the membership endpoint', async () => {
  const fetch = stubApi((path) => path.endsWith('/groups/search') ? [DEFAULT, EXTRA] : null);
  renderInConsole(<DeviceGroupMembershipModal open ids={[7, 9]} onClose={() => {}} onDone={async () => {}} />);
  await settled();
  fireEvent.click(screen.getByRole('combobox', { name: 'Group' }));
  fireEvent.click(await screen.findByRole('option', { name: 'Spare phones' }));
  fireEvent.click(screen.getByRole('button', { name: 'Apply group change' }));
  await settled();

  const call = fetch.mock.calls.find(([path]) => String(path).endsWith('/devices/groupBulk'));
  expect(call?.[1]?.method).toBe('POST');
  expect(JSON.parse(String(call?.[1]?.body))).toEqual({ ids: [7, 9], groups: [{ id: 2 }], action: 'set' });
});
