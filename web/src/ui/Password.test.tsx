import { fireEvent, render as renderBare, screen } from '@testing-library/react';
import { IntlProvider } from 'react-intl';
import { describe, expect, it } from 'vitest';
import { PasswordInput } from './Password';
import { render } from '../test/render';

/** The eye's tooltip text: its accessible description (Tooltip points the button at it). */
const tip = (button: HTMLElement) =>
  (button.getAttribute('aria-describedby') ?? '')
    .split(' ')
    .map((id) => document.getElementById(id)?.textContent ?? '')
    .join(' ')
    .trim();

describe('PasswordInput: the eye', () => {
  it('is named for its field, and its tooltip says Show or Hide, so a PIN field never says password', () => {
    render(<PasswordInput aria-label="Kiosk exit PIN" toggleLabel="Show PIN" />);
    const eye = screen.getByRole('button', { name: 'Show PIN' });
    expect(tip(eye)).toBe('Show');
    fireEvent.click(eye);
    expect(eye.getAttribute('aria-pressed')).toBe('true');
    expect(tip(eye)).toBe('Hide');
  });

  it('takes its name and tooltip from the locale’s messages', () => {
    const messages = {
      'password.toggle.name': 'Passwort anzeigen',
      'password.toggle.show': 'Anzeigen',
      'password.toggle.hide': 'Verbergen',
    };
    renderBare(
      <IntlProvider locale="de" defaultLocale="en" messages={messages}>
        <PasswordInput aria-label="Passwort" />
      </IntlProvider>,
    );
    const eye = screen.getByRole('button', { name: 'Passwort anzeigen' });
    expect(tip(eye)).toBe('Anzeigen');
    fireEvent.click(eye);
    expect(tip(eye)).toBe('Verbergen');
  });
});
