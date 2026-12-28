/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

import { fireEvent, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { render } from '../test/render';
import { LiveChannelBadge } from './LiveChannelBadge';

describe('LiveChannelBadge', () => {
  it('renders nothing when wsConnected is absent and not outsideSchedule (older server backwards compat)', () => {
    const { container } = render(<LiveChannelBadge />);
    expect(container.firstChild).toBeNull();
  });

  it('shows Live when wsConnected is true (even in adaptive mode or outsideSchedule)', () => {
    render(<LiveChannelBadge wsConnected powerMode="adaptive" outsideSchedule />);
    const btn = screen.getByRole('button', { name: 'Live' });
    expect(btn.classList.contains('v2-livechan--ok')).toBe(true);
    expect(btn.classList.contains('v2-livechan--pill')).toBe(true);
    const tipId = btn.getAttribute('aria-describedby');
    expect(tipId).toBeTruthy();
    expect(document.getElementById(tipId!)?.textContent).toContain('commands arrive immediately');
  });

  it('shows Checks in ~10m when offline in adaptive mode', () => {
    render(<LiveChannelBadge wsConnected={false} powerMode="adaptive" variant="inline" />);
    const btn = screen.getByRole('button', { name: 'Checks in ~10m' });
    expect(btn.classList.contains('v2-livechan--idle')).toBe(true);
    expect(btn.classList.contains('v2-livechan--inline')).toBe(true);
    const tipId = btn.getAttribute('aria-describedby');
    expect(document.getElementById(tipId!)?.textContent).toContain('Battery-saver');
  });

  it('shows No live channel with warning tone when offline in alwaysOn mode', () => {
    render(<LiveChannelBadge wsConnected={false} powerMode="alwaysOn" />);
    const btn = screen.getByRole('button', { name: 'No live channel' });
    expect(btn.classList.contains('v2-livechan--warn')).toBe(true);
    const tipId = btn.getAttribute('aria-describedby');
    expect(document.getElementById(tipId!)?.textContent).toContain('Always-on');
  });

  it('shows Polling when offline with no reported powerMode', () => {
    render(<LiveChannelBadge wsConnected={false} powerMode={null} />);
    const btn = screen.getByRole('button', { name: 'Polling' });
    expect(btn.classList.contains('v2-livechan--idle')).toBe(true);
    const tipId = btn.getAttribute('aria-describedby');
    expect(document.getElementById(tipId!)?.textContent).toContain('next check-in');
  });

  it('shows Scheduled quiet when outsideSchedule is true and socket is not open', () => {
    render(<LiveChannelBadge wsConnected={false} outsideSchedule />);
    const btn = screen.getByRole('button', { name: 'Scheduled quiet' });
    expect(btn.classList.contains('v2-livechan--idle')).toBe(true);
    expect(btn.getAttribute('aria-expanded')).toBe('false');
    fireEvent.click(btn);
    expect(btn.getAttribute('aria-expanded')).toBe('true');
    const tipId = btn.getAttribute('aria-describedby');
    expect(document.getElementById(tipId!)?.textContent).toContain('Outside check-in window');
  });

  it.each([
    ['adaptive', { wsConnected: false, powerMode: 'adaptive' }, 'Checks in ~10m'],
    ['polling', { wsConnected: false, powerMode: null }, 'Polling'],
    ['scheduledQuiet', { wsConnected: false, outsideSchedule: true }, 'Scheduled quiet'],
  ] as const)('keeps 7px ring dot (never .v2-sdot--s6) in inline variant for %s', (_state, props, name) => {
    render(<LiveChannelBadge {...props} variant="inline" />);
    const btn = screen.getByRole('button', { name });
    const dot = btn.querySelector('.v2-sdot');
    expect(dot).toBeTruthy();
    expect(dot?.classList.contains('v2-sdot--ring')).toBe(true);
    expect(dot?.classList.contains('v2-sdot--s7')).toBe(true);
    expect(dot?.classList.contains('v2-sdot--s6')).toBe(false);
  });
});
