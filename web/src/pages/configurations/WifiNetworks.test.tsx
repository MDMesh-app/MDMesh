// The Wi-Fi networks editor: switching management on, adding, editing and removing a network, and what counts as a change.
import { fireEvent, screen } from '@testing-library/react';
import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import { render } from '../../test/render';
import { chooseOption } from '../../test/select';
import { WifiNetworks, wifiNetworksSignature, type WifiNetwork } from './WifiNetworks';

let latest: { managed: boolean; networks: WifiNetwork[] };

function Harness({ managed = false, networks = [] }: { managed?: boolean; networks?: WifiNetwork[] }) {
  const [state, setState] = useState({ managed, networks });
  latest = state;
  return (
    <div className="v2">
      <WifiNetworks
        id="wifi"
        managed={state.managed}
        networks={state.networks}
        changed={false}
        onChange={(m, n) => setState({ managed: m, networks: n })}
      />
    </div>
  );
}

describe('WifiNetworks', () => {
  it('shows no list while the networks are not managed', () => {
    render(<Harness networks={[{ ssid: 'Warehouse-5G', security: 'wpa2', password: 'correct-horse' }]} />);
    expect(screen.queryByText('Add network')).toBeNull();
    expect(screen.queryByDisplayValue('Warehouse-5G')).toBeNull();
  });

  it('adds, edits and removes a network', () => {
    render(<Harness managed />);
    fireEvent.click(screen.getByRole('button', { name: 'Add network' }));
    fireEvent.change(screen.getByLabelText('Name (SSID)'), { target: { value: 'Warehouse-5G' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'correct-horse' } });
    fireEvent.click(screen.getByLabelText('Hidden network'));
    expect(latest.networks).toEqual([{ ssid: 'Warehouse-5G', security: 'wpa2', password: 'correct-horse', hidden: true }]);
    chooseOption(screen.getByRole('combobox', { name: 'Security' }), 'Open');
    expect(screen.queryByLabelText('Password')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Remove network' }));
    expect(latest.networks).toEqual([]);
    expect(screen.getByText(/Saving removes the networks the agent added/)).toBeTruthy();
  });

  it('switches management on and keeps the list when it goes off', () => {
    render(<Harness networks={[{ ssid: 'Guest', security: 'open' }]} />);
    fireEvent.click(screen.getByRole('radio', { name: 'Managed' }));
    expect(latest.managed).toBe(true);
    fireEvent.click(screen.getByRole('radio', { name: 'Not managed' }));
    expect(latest.managed).toBe(false);
    expect(latest.networks).toHaveLength(1);
  });

  it('counts a change only while the networks are managed, whatever the order', () => {
    const a = { ssid: 'A', security: 'wpa2', password: 'password-a' };
    const b = { ssid: 'B', security: 'open' };
    expect(wifiNetworksSignature(null, [a])).toBe(wifiNetworksSignature(false, [b]));
    expect(wifiNetworksSignature(true, [a, b])).toBe(wifiNetworksSignature(true, [b, a]));
    expect(wifiNetworksSignature(true, [a])).not.toBe(wifiNetworksSignature(true, [{ ...a, password: 'password-c' }]));
    expect(wifiNetworksSignature(true, [])).not.toBe(wifiNetworksSignature(null, []));
  });
});
