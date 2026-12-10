import { fireEvent, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ServiceCustomersPage } from './ServiceCustomersPage';
import { renderInConsole, settled, stubApi } from '../test/console';

afterEach(() => vi.restoreAllMocks());

describe('ServiceCustomersPage', () => {
  it.each([
    ['Suspend', 'Suspend customer', 'dialog', 'active'],
    ['Resume', 'Resume customer', 'dialog', 'suspended'],
    ['Terminate', 'Terminate customer', 'alertdialog', 'active'],
    ['Plan', 'Save limits', 'dialog', 'active'],
  ])('shows a failed %s action inside its own dialog', async (action, submit, role, status) => {
    const fetch = stubApi((path) => path.endsWith('/private/service/customers') ? [{
      id: 7, name: 'Example Family', serviceStatus: status, userCount: 1, deviceCount: 0,
      deviceLimit: 0, userLimit: 0, applicationLimit: 0, sizeLimit: 0,
    }] : null);
    const normal = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (String(input).includes('/private/service/customers/7')) {
        return new Response(JSON.stringify({ status: 'ERROR', message: 'error.password.wrong', data: null }), {
          headers: { 'Content-Type': 'application/json' },
        });
      }
      return normal(input, init);
    });
    renderInConsole(<ServiceCustomersPage />);

    fireEvent.click(await screen.findByRole('button', { name: action }));
    const dialog = within(await screen.findByRole(role));
    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: 'wrong' } });
    fireEvent.click(dialog.getByRole('button', { name: submit }));

    expect(await dialog.findByRole('alert')).toHaveProperty('textContent', 'Your current password is not correct.');
    expect(screen.getAllByRole('alert')).toHaveLength(1);
  });

  it('keeps a failed customer creation error in the create dialog', async () => {
    const fetch = stubApi((path, init) => {
      if (path.endsWith('/private/service/customers') && init?.method === 'GET') return [];
      return null;
    });
    const normal = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (String(input).endsWith('/private/service/customers') && init?.method === 'POST') {
        return new Response(JSON.stringify({ status: 'ERROR', message: 'error.password.wrong', data: null }), {
          headers: { 'Content-Type': 'application/json' },
        });
      }
      return normal(input, init);
    });
    renderInConsole(<ServiceCustomersPage />);
    await settled();

    fireEvent.click(screen.getAllByRole('button', { name: 'Create customer' })[0]);
    const dialog = within(await screen.findByRole('dialog', { name: 'Create customer' }));
    fireEvent.change(dialog.getByLabelText('Customer name'), { target: { value: 'Example Family' } });
    fireEvent.change(dialog.getByLabelText('Administrator name'), { target: { value: 'Example Parent' } });
    fireEvent.change(dialog.getByLabelText('Administrator email'), { target: { value: 'parent@example.test' } });
    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: 'secret' } });
    fireEvent.click(dialog.getByRole('button', { name: 'Create customer' }));

    expect(await dialog.findByRole('alert')).toHaveProperty('textContent', 'error.password.wrong');
    expect(screen.getAllByRole('alert')).toHaveLength(1);
  });
});
