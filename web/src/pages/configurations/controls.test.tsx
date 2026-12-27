// The config editor's selects name what an unset value does when the console knows it, instead of "—".
import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { CONFIG_FIELDS } from '../../data/configFields';
import { render } from '../../test/render';
import { FieldControl } from './controls';

const field = (key: string) => CONFIG_FIELDS.find((f) => f.key === key)!;

function show(key: string, value: unknown) {
  render(
    <>
      <span id="l">{field(key).label}</span>
      <FieldControl def={field(key)} value={value} stored={value} onChange={() => {}} labelId="l" />
    </>,
  );
  return screen.getByRole('combobox', { name: field(key).label });
}

describe('an enum select left unset', () => {
  it('Setup Wi-Fi security shows WPA/WPA2 (default), the enrollment QR’s choice', () => {
    expect(show('wifiSecurityType', null).textContent).toBe('WPA/WPA2 (default)');
  });

  it('a set value shows that value', () => {
    expect(show('wifiSecurityType', 'WEP').textContent).toBe('WEP');
  });

  it('Connectivity keeps “—”: unset leaves each device’s own mode, which differs by device', () => {
    expect(show('connectivityMode', null).textContent).toBe('—');
  });
});
