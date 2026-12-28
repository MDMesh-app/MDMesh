// Cross-host command confirmation & i18n titleMessage invariants (guards against sibling-host divergence):
// 1. Every disruptive/destructive template in ACTION_TEMPLATES requires confirmation (or a dedicated customDialog).
// 2. DevicesPage row-menu contributions (CORE_LIST_ACTIONS) route confirmed commands through CoreDevicesParts.action
//    (ActionDialog) rather than helpers.sendCommand, and fail safe (return null) when dialog wiring is absent.
// 3. ActionDialog (DeviceDetailPage + DevicesPage) and RunActionModal (DevicesPage bulk bar) both gate disruptive
//    actions behind confirmation and format localized `titleMessage` descriptors under `en-XA`.
import { fireEvent, render as renderBare, screen, within } from '@testing-library/react';
import { defineMessages, IntlProvider, type NoMessageValues } from 'react-intl';
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  ACTION_TEMPLATES,
  isBulkForbidden,
  requiresActionDialog,
  type CommandTemplateExt,
} from '../../api/commands';
import type { DeviceView } from '../../api/devices';
import { ActionDialog } from '../../pages/DeviceDetailControl';
import { renderInConsole, ROLES, settled, stubApi } from '../../test/console';
import { RunActionModal } from '../../ui/BulkModals';
import { DeviceInspectorDrawer } from '../../ui/DeviceInspectorDrawer';
import { ToastProvider } from '../../ui/toast';
import { UndoProvider } from '../../ui/UndoBar';
import type { DeviceActionHelpers, ListRowActionContribution } from '../types';
import { CORE_LIST_ACTIONS, withCoreDevicesParts, type CoreDevicesParts } from './lists';

const DEVICE: DeviceView = {
  id: 1,
  number: 'WH-101',
  description: 'Loading dock',
  configurationId: 3,
  lastUpdate: Date.now(),
};

const WIPED_DEVICE: DeviceView = {
  ...DEVICE,
  id: 2,
  number: 'WH-102',
  wipedAt: Date.now() - 60_000,
};

function makeHelpers() {
  const sendCommand = vi.fn<DeviceActionHelpers['sendCommand']>().mockResolvedValue(true);
  const helpers: DeviceActionHelpers = {
    toast: { push: vi.fn() },
    refresh: vi.fn(),
    sendCommand,
  };
  return { helpers, sendCommand };
}

function makeParts() {
  const action = vi.fn<CoreDevicesParts['action']>();
  const parts: CoreDevicesParts = {
    row: {
      move: () => ({ key: 'move', label: 'Change configuration', onSelect: vi.fn() }),
      delete: () => ({ key: 'delete', label: 'Delete', danger: true, onSelect: vi.fn() }),
    },
    action,
    bulk: { run: vi.fn(), sync: vi.fn(), move: vi.fn(), exportCsv: vi.fn(), delete: vi.fn() },
  };
  return { parts, action };
}

afterEach(() => vi.restoreAllMocks());

describe('multi-host command confirmation invariants', () => {
  const confirmedTemplates = ACTION_TEMPLATES.filter(
    (t) => (t.group === 'disruptive' || t.group === 'destructive') && !t.customDialog,
  );

  it('requires confirmation and dialog metadata on every disruptive and destructive command', () => {
    const keys = new Set(confirmedTemplates.map((t) => t.key));
    for (const required of ['lock', 'reboot', 'passcode-reset', 'wipe', 'kiosk-exit']) {
      expect(keys.has(required), `expected confirmed command ${required}`).toBe(true);
    }
    for (const t of confirmedTemplates) {
      expect(requiresActionDialog(t), `${t.key} must require ActionDialog`).toBe(true);
      expect(t.confirm, `${t.key} must declare confirm mode`).toMatch(/^(simple|type-to-confirm)$/);
      expect(t.title?.trim(), `${t.key} must declare non-empty title`).toBeTruthy();
    }
  });

  it('routes every confirmed DevicesPage row-menu command through ActionDialog, never direct sendCommand', () => {
    const templateByKey = new Map(ACTION_TEMPLATES.map((t) => [t.key, t]));
    const deviceRowActions = CORE_LIST_ACTIONS.filter(
      (c): c is Extract<ListRowActionContribution, { list: 'devices' }> =>
        c.slot === 'list.rowAction' && c.list === 'devices',
    );
    const commandRowActions = deviceRowActions.filter((c) => templateByKey.has(c.id));
    expect(commandRowActions.map((c) => c.id)).toContain('lock');

    for (const contrib of commandRowActions) {
      const template = templateByKey.get(contrib.id)!;
      const { helpers, sendCommand } = makeHelpers();
      const { parts, action } = makeParts();
      const wrapped = withCoreDevicesParts(helpers, parts);

      const item = contrib.item(DEVICE, wrapped);
      expect(item, `row action ${contrib.id} must render for active device`).not.toBeNull();
      expect(item!.disabled).toBe(false);

      // Selecting the menu item respects requiresActionDialog(template).
      item!.onSelect();
      if (requiresActionDialog(template)) {
        expect(action, `${contrib.id} must open ActionDialog`).toHaveBeenCalledWith(DEVICE, template);
        expect(sendCommand, `${contrib.id} must never bypass ActionDialog`).not.toHaveBeenCalled();

        // Fail safe: without CoreDevicesParts.action wired, never fall back to direct sendCommand.
        expect(contrib.item(DEVICE, helpers), `${contrib.id} must hide when dialog wiring is absent`).toBeNull();
      } else {
        expect(sendCommand, `safe action ${contrib.id} dispatches directly`).toHaveBeenCalledTimes(1);
        expect(action).not.toHaveBeenCalled();
      }

      // Wiped devices always disable command row actions.
      const wipedItem = contrib.item(WIPED_DEVICE, wrapped);
      expect(wipedItem?.disabled, `${contrib.id} must be disabled for wiped devices`).toBe(true);
    }
  });

  it('gates every confirmed template in ActionDialog and honors localized titleMessage under en-XA', () => {
    for (const t of confirmedTemplates) {
      const onSend = vi.fn();
      const onCancel = vi.fn();
      const messageId = t.titleMessage?.id != null ? String(t.titleMessage.id) : undefined;
      const pseudoTitle = messageId ? `[Ṕśéûđö:${messageId}]` : undefined;
      const messages = messageId && pseudoTitle ? { [messageId]: pseudoTitle } : {};
      const expectedTitle = pseudoTitle ?? t.title ?? t.label;

      const { unmount } = renderBare(
        <IntlProvider locale="en-XA" defaultLocale="en" messages={messages}>
          <ActionDialog open template={t} device={DEVICE} busy={false} onCancel={onCancel} onSend={onSend} />
        </IntlProvider>,
      );

      const dialogRole = t.danger ? 'alertdialog' : 'dialog';
      const dialog = screen.getByRole(dialogRole, { name: expectedTitle });
      expect(dialog).toBeTruthy();
      expect(onSend).not.toHaveBeenCalled();

      if (t.titleMessage && pseudoTitle) {
        expect(screen.queryByRole(dialogRole, { name: t.title })).toBeNull();
      }

      if (t.confirm === 'type-to-confirm') {
        const confirmBtn = within(dialog).getByRole('button', { name: t.label });
        expect(confirmBtn.hasAttribute('disabled')).toBe(true);
      }

      fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
      expect(onCancel).toHaveBeenCalledTimes(1);
      expect(onSend).not.toHaveBeenCalled();
      unmount();
    }

    // Synthetic check: any future template given a titleMessage is also formatted in ActionDialog under en-XA.
    const syntheticMessages = defineMessages<{ lock: NoMessageValues }>({
      lock: { id: 'device.action.lock.title', defaultMessage: 'Lock device?' },
    });
    const lockWithMessage: CommandTemplateExt = {
      ...ACTION_TEMPLATES.find((t) => t.key === 'lock')!,
      titleMessage: syntheticMessages.lock,
    };
    const { unmount } = renderBare(
      <IntlProvider locale="en-XA" defaultLocale="en" messages={{ 'device.action.lock.title': '[Łöçķ đéṽîçé?]' }}>
        <ActionDialog open template={lockWithMessage} device={DEVICE} busy={false} onCancel={vi.fn()} onSend={vi.fn()} />
      </IntlProvider>,
    );
    expect(screen.getByRole('alertdialog', { name: '[Łöçķ đéṽîçé?]' })).toBeTruthy();
    expect(screen.queryByRole('alertdialog', { name: 'Lock device?' })).toBeNull();
    unmount();
  });

  it('gates bulkable disruptive commands in RunActionModal and honors en-XA titleMessage', async () => {
    const bulkDisruptive = confirmedTemplates.filter((t) => !isBulkForbidden(t.request.type));
    expect(bulkDisruptive.map((t) => t.key)).toEqual(expect.arrayContaining(['lock', 'reboot', 'kiosk-exit']));
    expect(bulkDisruptive.some((t) => t.titleMessage)).toBe(true);

    for (const t of bulkDisruptive) {
      const sent: unknown[] = [];
      stubApi((path, init) => {
        if (String(path).endsWith('/bulk/commands') && init?.method === 'POST') {
          sent.push(JSON.parse(String(init.body)));
          return { queued: 1, skipped: [] };
        }
        return null;
      });

      const messageId = t.titleMessage?.id != null ? String(t.titleMessage.id) : undefined;
      const pseudoTitle = messageId ? `[Ṕśéûđö:${messageId}]` : undefined;
      const messages = messageId && pseudoTitle ? { [messageId]: pseudoTitle } : {};
      const expectedTitle = pseudoTitle ?? t.title ?? t.label;

      const { unmount } = renderBare(
        <IntlProvider locale="en-XA" defaultLocale="en" messages={messages}>
          <ToastProvider>
            <RunActionModal
              open
              deviceIds={[DEVICE.id]}
              devices={[{ id: DEVICE.id, configurationId: DEVICE.configurationId }]}
              onClose={vi.fn()}
              onDone={vi.fn()}
            />
          </ToastProvider>
        </IntlProvider>,
      );

      const labelPattern = new RegExp(`^${t.label.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}`);
      fireEvent.click(await screen.findByRole('button', { name: labelPattern }));

      // Clicking a disruptive action must move to its confirmation step, never queue immediately.
      expect(sent).toEqual([]);
      expect(await screen.findByRole('dialog', { name: expectedTitle })).toBeTruthy();
      if (t.titleMessage && pseudoTitle) {
        expect(screen.queryByRole('dialog', { name: t.title })).toBeNull();
      }

      await settled();
      expect(sent).toEqual([]);
      unmount();
    }
  });

  it('gates Lock and Reboot in DeviceInspectorDrawer behind ActionDialog (alertdialog) with zero immediate POST', async () => {
    const commandPosts: unknown[] = [];
    stubApi((path, init) => {
      if (String(path).endsWith('/state')) return { battery: 82 };
      if (String(path).endsWith('/telemetry')) return {};
      if (String(path).endsWith('/commands') && (!init?.method || init.method === 'GET')) return [];
      if (String(path).endsWith('/commands') && init?.method === 'POST') {
        commandPosts.push(JSON.parse(String(init.body)));
        return { id: 101 };
      }
      if (String(path).includes('/sync') && init?.method === 'POST') return { connected: true };
      return null;
    });

    renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer
          device={DEVICE}
          configurations={[{ id: 3, name: 'Warehouse' }]}
          canEdit
          placement="docked"
          onClose={vi.fn()}
        />
      </UndoProvider>,
      { user: ROLES.admin },
    );
    await screen.findByText('WH-101');
    await settled();

    for (const [buttonLabel, expectedTitle] of [
      ['Lock', 'Lock device?'],
      ['Reboot', 'Reboot device?'],
    ] as const) {
      fireEvent.click(screen.getByRole('button', { name: buttonLabel }));
      const dialog = await screen.findByRole('alertdialog', { name: expectedTitle });
      expect(commandPosts).toEqual([]);
      fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    }
    expect(commandPosts).toEqual([]);
  });
});
