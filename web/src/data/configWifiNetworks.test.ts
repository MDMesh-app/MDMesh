import { describe, expect, it } from 'vitest';
import { hasWifiNetworkProblem, readWifiNetworks, wifiNetworkProblem, wifiNetworksSignature, type ConfigWifiNetwork } from './configWifiNetworks';

const n = (over: Partial<ConfigWifiNetwork>): ConfigWifiNetwork => ({ ssid: 'Office', security: 'wpa', password: '12345678', hidden: false, ...over });
const problem = (over: Partial<ConfigWifiNetwork>) => wifiNetworkProblem([n(over)], 0);

describe('configuration Wi-Fi networks', () => {
  it('reads a stored list, and anything else as none', () => {
    expect(readWifiNetworks([{ ssid: 'Guest', security: 'open', hidden: true }, null, 'x'])).toEqual([
      { ssid: 'Guest', security: 'open', password: undefined, hidden: true },
    ]);
    expect(readWifiNetworks(undefined)).toEqual([]);
  });

  it('takes what the agent takes', () => {
    expect(problem({})).toBeNull();
    expect(problem({ password: 'x'.repeat(63) })).toBeNull();
    expect(problem({ password: 'aB'.repeat(32) })).toBeNull(); // 64 hex digits
    expect(problem({ security: 'open', password: '' })).toBeNull();
    expect(problem({ ssid: 'é'.repeat(16) })).toBeNull(); // 32 bytes
    expect(problem({ security: 'wep', password: 'abcde' })).toBeNull();
    expect(problem({ security: 'wep', password: '0123456789' })).toBeNull(); // 10 hex digits
  });

  it('names what is wrong', () => {
    expect(problem({ ssid: '' })).toBe('ssid');
    expect(problem({ ssid: 'é'.repeat(17) })).toBe('ssid');
    expect(problem({ security: 'open', password: 'secret12' })).toBe('openPassword');
    expect(problem({ password: 'short' })).toBe('wpaPassword');
    expect(problem({ password: 'pässword' })).toBe('wpaPassword');
    expect(problem({ security: 'wpa3', password: 'aB'.repeat(32) })).toBe('wpa3Password');
    expect(problem({ security: 'wep', password: '12345678' })).toBe('wepKey');
    const twice = [n({}), n({ security: 'open', password: '' })];
    expect(wifiNetworkProblem(twice, 0)).toBeNull();
    expect(wifiNetworkProblem(twice, 1)).toBe('duplicate');
    expect(hasWifiNetworkProblem(twice)).toBe(true);
  });

  it('compares lists by their networks, not by how they were stored', () => {
    expect(wifiNetworksSignature(undefined)).toBe(wifiNetworksSignature([]));
    expect(wifiNetworksSignature([{ ssid: 'A', security: 'open' }])).toBe(wifiNetworksSignature([{ ssid: 'A', security: 'open', password: '', hidden: false }]));
    expect(wifiNetworksSignature([n({})])).not.toBe(wifiNetworksSignature([n({ password: '87654321' })]));
  });
});
