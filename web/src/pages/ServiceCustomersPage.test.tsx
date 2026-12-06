import { fireEvent, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ServiceCustomersPage } from './ServiceCustomersPage';
import { renderInConsole, settled, stubApi } from '../test/console';

afterEach(() => vi.restoreAllMocks());

describe('ServiceCustomersPage', () => {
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
