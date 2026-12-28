// Network telemetry rendering on the core Device Detail rail and Telemetry tab (issue #561).
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { screen, within } from '@testing-library/react';
import { IntlProvider } from 'react-intl';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import type { TelemetrySnapshot } from '../api/telemetry';
import { CORE_DEVICE_RAIL, coreDeviceRailTitle } from '../ext/core/device';
import { networkLinkRailItems } from '../ext/core/networkTelemetry';
import { renderInConsole, settled, stubApi } from '../test/console';
import { render } from '../test/render';
import { KeyValueGroup } from '../ui/KeyValueList';
import { TelemetryTab } from './DeviceDetailTabs';

const DEVICE = { id: 9, number: 'POS-9', description: 'Checkout 9', configurationId: 3, lastUpdate: Date.now() };
const VECTORS = JSON.parse(
  readFileSync(resolve(import.meta.dirname, '../../../proto/vectors/network-telemetry.json'), 'utf8'),
) as {
  snapshots: Array<{ name: string; identity?: Record<string, unknown>; dynamic?: Record<string, unknown> }>;
};

function rowValue(container: HTMLElement, label: string): string | null {
  const dt = within(container).queryByText(label, { selector: 'dt' });
  return dt?.nextElementSibling?.textContent ?? null;
}

describe('network telemetry on the device page (#561)', () => {
  it('renders Wi-Fi MAC, randomized MAC, link diagnostics, IPv6, gateway, DNS, and VPN without leaking to Other', () => {
    const wifi = VECTORS.snapshots.find((s) => s.name === 'wifi-randomized-api33')!;
    render(<TelemetryTab telemetry={{ identity: wifi.identity, dynamic: wifi.dynamic }} loaded />);

    const network = screen.getByRole('region', { name: 'Network' });
    expect(rowValue(network, 'Connection')).toBe('Wi-Fi');
    expect(rowValue(network, 'VPN')).toBe('Active');
    expect(rowValue(network, 'Wi-Fi network')).toBe('CorpWiFi');
    expect(rowValue(network, 'Access point')).toBe('7c:2e:bd:11:22:33');
    expect(rowValue(network, 'Wi-Fi MAC')).toBe('a4:5e:60:c1:22:33');
    expect(rowValue(network, 'Randomized MAC')).toBe('da:a1:19:44:55:66');
    expect(rowValue(network, 'MAC randomization')).toBe('Persistent (per network)');
    expect(rowValue(network, 'Wi-Fi band')).toBe('5 GHz (5180 MHz)');
    expect(rowValue(network, 'Wi-Fi standard')).toBe('Wi-Fi 6 (802.11ax)');
    expect(rowValue(network, 'Wi-Fi security')).toBe('WPA3-Personal (SAE)');
    expect(rowValue(network, 'Local IP')).toBe('10.20.4.51');
    expect(rowValue(network, 'IPv6')).toBe('2001:db8::51');
    expect(rowValue(network, 'Gateway')).toBe('10.20.4.1');
    expect(rowValue(network, 'DNS')).toBe('10.20.0.10, 10.20.0.11');
    expect(screen.queryByRole('region', { name: 'Other' })).toBeNull();
  });

  it('renders Ethernet and 5G cellular snapshots cleanly', () => {
    const eth = VECTORS.snapshots.find((s) => s.name === 'ethernet-kiosk')!;
    const { unmount } = render(<TelemetryTab telemetry={{ identity: eth.identity, dynamic: eth.dynamic }} loaded />);
    const ethNet = screen.getByRole('region', { name: 'Network' });
    expect(rowValue(ethNet, 'Connection')).toBe('Ethernet');
    expect(rowValue(ethNet, 'Wi-Fi MAC')).toBe('a4:5e:60:c1:22:33');
    expect(rowValue(ethNet, 'Local IP')).toBe('192.168.10.42');
    expect(rowValue(ethNet, 'Gateway')).toBe('192.168.10.1');
    expect(rowValue(ethNet, 'VPN')).toBeNull();
    expect(screen.queryByRole('region', { name: 'Other' })).toBeNull();
    unmount();

    const cell = VECTORS.snapshots.find((s) => s.name === 'cellular-5g')!;
    render(<TelemetryTab telemetry={{ dynamic: cell.dynamic }} loaded />);
    const cellNet = screen.getByRole('region', { name: 'Network' });
    expect(rowValue(cellNet, 'Connection')).toBe('Mobile data');
    expect(rowValue(cellNet, 'Mobile operator')).toBe('T-Mobile');
    expect(rowValue(cellNet, 'Mobile network')).toBe('5G');
    expect(rowValue(cellNet, 'IPv6')).toBe('2607:fb90::1');
    expect(screen.queryByRole('region', { name: 'Other' })).toBeNull();
  });

  it('handles absent and malformed telemetry safely without crashing or leaking to Other', () => {
    expect(networkLinkRailItems(null)).toEqual([]);
    expect(networkLinkRailItems(undefined)).toEqual([]);
    expect(networkLinkRailItems({})).toEqual([]);
    expect(
      networkLinkRailItems({
        identity: { wifiMac: '02:00:00:00:00:00' },
        dynamic: {
          wifiRandomizedMac: 42,
          wifiMacRandomization: '   ',
          vpnActive: 'true',
          ipv6Address: ['not-a-string'],
          gateway: { bad: true },
          dnsServers: [123, null, ''],
        },
      }),
    ).toEqual([]);

    render(
      <TelemetryTab
        loaded
        telemetry={{
          identity: { wifiMac: '02:00:00:00:00:00' },
          dynamic: {
            networkType: 'wifi',
            wifiBssid: '00:00:00:00:00:00',
            wifiRandomizedMac: 'not-a-mac',
            wifiMacRandomization: 99,
            wifiFrequencyMhz: -1,
            wifiStandard: null,
            wifiSecurityType: {},
            ipv6Address: 123,
            gateway: '',
            dnsServers: [{ bad: true }],
            vpnActive: 'yes',
            cellularNetworkType: [],
          },
        }}
      />,
    );
    const network = screen.getByRole('region', { name: 'Network' });
    expect(rowValue(network, 'Wi-Fi MAC')).toBe('—');
    expect(rowValue(network, 'Randomized MAC')).toBe('—');
    expect(rowValue(network, 'DNS')).toBe('—');
    expect(screen.queryByRole('region', { name: 'Other' })).toBeNull();
  });

  it('shows Wi-Fi MAC and link details in the core Network rail group and filters placeholder MACs', async () => {
    const showRail = async (telemetry: TelemetrySnapshot) => {
      stubApi((path) => {
        const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
        if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: {} };
        if (p === `/devices/number/${DEVICE.number}`) return DEVICE;
        if (p === `/agent/v1/devices/${DEVICE.number}/state`) return { battery: 90, charging: true, locked: false };
        if (p === `/agent/v1/devices/${DEVICE.number}/telemetry`) return telemetry;
        return null;
      });
      return renderInConsole(<AppRoutes />, { path: `/devices/${DEVICE.number}?tab=activity` });
    };

    const wifi = VECTORS.snapshots.find((s) => s.name === 'wifi-randomized-api33')!;
    const first = await showRail({ identity: { wifiMac: 'A4:5E:60:C1:22:33' }, dynamic: wifi.dynamic });
    const rail = await screen.findByRole('complementary', { name: 'Device' });
    expect(await within(rail).findByText('a4:5e:60:c1:22:33')).toBeTruthy();
    expect(rowValue(rail, 'Wi-Fi MAC')).toBe('a4:5e:60:c1:22:33');
    expect(rowValue(rail, 'Randomized MAC')).toBe('da:a1:19:44:55:66');
    expect(rowValue(rail, 'MAC randomization')).toBe('Persistent (per network)');
    expect(rowValue(rail, 'VPN')).toBe('Active');
    expect(rowValue(rail, 'IPv6')).toBe('2001:db8::51');
    expect(rowValue(rail, 'Gateway')).toBe('10.20.4.1');
    expect(rowValue(rail, 'DNS')).toBe('10.20.0.10, 10.20.0.11');
    await settled();
    first.unmount();

    const second = await showRail({ identity: { wifiMac: '02:00:00:00:00:00' }, dynamic: { networkType: 'wifi' } });
    const rail2 = await screen.findByRole('complementary', { name: 'Device' });
    await settled();
    expect(within(rail2).queryByText('Wi-Fi MAC', { selector: 'dt' })).toBeNull();
    second.unmount();
  });

  it('localizes the Network rail group title and labels using the active locale', () => {
    const group = CORE_DEVICE_RAIL.find((item) => item.id === 'network');
    if (!group) throw new Error('Network core rail group not registered');
    render(
      <IntlProvider
        locale="de"
        defaultLocale="en"
        messages={{
          'device.telemetry.networkTitle': 'Netzwerk',
          'device.telemetry.wifiMac': 'WLAN-MAC',
          'device.telemetry.wifiMacRandomization': 'MAC-Randomisierung',
          'device.telemetry.macRandomization.persistent': 'Persistent (pro Netzwerk)',
        }}
      >
        <KeyValueGroup
          title={coreDeviceRailTitle(group)}
          items={networkLinkRailItems({
            identity: { wifiMac: 'a4:5e:60:c1:22:33' },
            dynamic: { wifiMacRandomization: 'persistent' },
          })}
        />
      </IntlProvider>,
    );
    expect(screen.getByText('Netzwerk')).toBeTruthy();
    expect(screen.getByText('WLAN-MAC')).toBeTruthy();
    expect(screen.getByText('a4:5e:60:c1:22:33').classList.contains('is-mono')).toBe(true);
    expect(screen.getByText('Persistent (pro Netzwerk)')).toBeTruthy();
  });
});
