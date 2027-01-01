// Core's row and bulk actions on the Devices and Apps lists. Ring is a plain command, written as a fork would write
// one. Lock and the other actions open the page's own dialogs (ActionDialog, Change configuration, Delete, Run action,
// the checksum and remove dialogs), so the page builds them and hands them over with the list's helpers (withCore*Parts),
// and the contributions here only pick theirs out. Core's columns stay the page's own: see ORDER.devicesColumn.
import { defineMessages, type NoMessageValues } from 'react-intl';
import type { Application } from '../../api/applications';
import { ACTION_TEMPLATES, requiresActionDialog, type CommandTemplateExt } from '../../api/commands';
import { scheduleDelayFor } from '../../data/fleetHealth';
import type { DeviceView } from '../../api/devices';
import {
  IconDownload,
  IconLock,
  IconPlay,
  IconRing,
  IconSliders,
  IconStopRing,
  IconSync,
  IconTrash,
} from '../../ui/icons';
import type { MenuItem } from '../../ui/Menu';
import type {
  DeviceActionHelpers,
  ListBulkActionContribution,
  ListRowActionContribution,
  RowActionHelpers,
} from '../types';
import { CORE_ACTION_ACCESS } from './access';
import { ORDER } from './order';

/** What the Devices page builds for core's actions. Page-private: not part of the helpers' public shape. */
export interface CoreDevicesParts {
  /** "Change configuration" and "Delete" for one row. */
  row: Record<'move' | 'delete', (device: DeviceView) => MenuItem>;
  /** Opens a confirmation or parameter dialog before queueing a core command template on one device. */
  action: (device: DeviceView, template: CommandTemplateExt) => void;
  /** The bulk bar's own buttons, on the page's selection. */
  bulk: Record<'run' | 'move' | 'delete', () => void> & {
    sync: (devices: readonly DeviceView[]) => Promise<void>;
    exportCsv: (devices: readonly DeviceView[]) => void;
  };
}

/** What the Apps library builds for core's row actions: each null where it does not apply to the app. */
export interface CoreAppsParts {
  row: Record<'checksum' | 'remove', (app: Application) => MenuItem | null>;
}

// Kept beside the helpers, not on them: nothing an extension's action gets leads to them (as ext/core/device.tsx).
const DEVICES = new WeakMap<object, CoreDevicesParts>();
const APPS = new WeakMap<object, CoreAppsParts>();

/**
 * A copy of the Devices list's helpers that core's actions find their parts by. Frozen: every action gets this one
 * object, so none may swap a helper out from under the others (core's Lock and Ring among them).
 */
export function withCoreDevicesParts(helpers: DeviceActionHelpers, parts: CoreDevicesParts): DeviceActionHelpers {
  const copy = Object.freeze({ ...helpers });
  DEVICES.set(copy, parts);
  return copy;
}

/** A copy of the Apps library's helpers that core's actions find their parts by, frozen as the Devices one. */
export function withCoreAppsParts(helpers: RowActionHelpers, parts: CoreAppsParts): RowActionHelpers {
  const copy = Object.freeze({ ...helpers });
  APPS.set(copy, parts);
  return copy;
}

const editDevices = CORE_ACTION_ACCESS.editDevices;

/**
 * A command from the device row menu: templates requiring confirmation or inputs route through the page's
 * ActionDialog, while safe zero-input commands (Ring) dispatch immediately. Greyed out for a wiped device: it erased
 * itself, so nothing would run it.
 */
function command(
  id: 'lock' | 'ring' | 'ring-stop',
  label: string,
  icon: MenuItem['icon'],
  order: number,
): ListRowActionContribution {
  const template = ACTION_TEMPLATES.find((t) => t.key === id);
  return {
    slot: 'list.rowAction',
    list: 'devices',
    id,
    order,
    requires: editDevices,
    item: (device, helpers) => {
      if (!template) return null;
      const needsDialog = requiresActionDialog(template);
      const openDialog = DEVICES.get(helpers)?.action;
      if (needsDialog && !openDialog) return null;
      return {
        key: id,
        label,
        icon,
        disabled: device.wipedAt != null,
        onSelect: () => {
          const scheduleDelayed = scheduleDelayFor(device, template.request.type, Date.now()) !== null;
          if ((needsDialog || scheduleDelayed) && openDialog) openDialog(device, template);
          else void helpers.sendCommand([device], { label, request: template.request });
        },
      };
    },
  };
}

function deviceRow(id: 'move' | 'delete'): ListRowActionContribution {
  return {
    slot: 'list.rowAction',
    list: 'devices',
    id,
    order: ORDER.devicesRowAction[id],
    requires: editDevices,
    item: (device, helpers) => DEVICES.get(helpers)?.row[id](device) ?? null,
  };
}

function appRow(id: 'checksum' | 'remove'): ListRowActionContribution {
  return {
    slot: 'list.rowAction',
    list: 'apps',
    id,
    order: ORDER.appsRowAction[id],
    requires: id === 'remove' ? CORE_ACTION_ACCESS.removeApp : CORE_ACTION_ACCESS.setAppChecksum,
    item: (app, helpers) => APPS.get(helpers)?.row[id](app) ?? null,
  };
}

function bulk(id: 'run' | 'move' | 'delete', label: string, icon: ListBulkActionContribution['icon'], danger?: boolean) {
  return {
    slot: 'list.bulkAction',
    list: 'devices',
    id,
    order: ORDER.devicesBulkAction[id],
    requires: editDevices,
    label,
    icon,
    ...(danger ? { danger } : {}),
    run: (_devices, helpers) => DEVICES.get(helpers)?.bulk[id](),
  } satisfies ListBulkActionContribution;
}

/** Translatable labels for core's row & bulk actions; the public extension contract keeps `label: string`. */
export const CORE_ROW_ACTION_MESSAGES = defineMessages<Record<'ring-stop', NoMessageValues>>({
  'ring-stop': { id: 'devices.row.stopRinging', defaultMessage: 'Stop ringing' },
});
export const CORE_BULK_ACTION_MESSAGES = defineMessages<Record<'sync' | 'export-csv', NoMessageValues>>({
  sync: { id: 'devices.bulk.sync', defaultMessage: 'Sync' },
  'export-csv': { id: 'devices.bulk.exportCsv', defaultMessage: 'Export CSV' },
});
export const CORE_BULK_ACTION_PENDING_MESSAGES = defineMessages<Record<'sync', NoMessageValues>>({
  sync: { id: 'devices.bulk.syncing', defaultMessage: 'Syncing' },
});

/**
 * Devices write actions need edit_devices, while Export CSV reads only and is available to any viewer who can select
 * rows; the Apps ones need the library permission their endpoint checks (core/access.ts), and the page decides per
 * app, as before.
 */
export const CORE_LIST_ACTIONS: readonly (ListRowActionContribution | ListBulkActionContribution)[] = [
  command('lock', 'Lock', <IconLock size={15} />, ORDER.devicesRowAction.lock),
  command('ring', 'Ring', <IconRing size={15} />, ORDER.devicesRowAction.ring),
  command(
    'ring-stop',
    CORE_ROW_ACTION_MESSAGES['ring-stop'].defaultMessage as string,
    <IconStopRing size={15} />,
    ORDER.devicesRowAction.ring + 50,
  ),
  deviceRow('move'),
  deviceRow('delete'),
  appRow('checksum'),
  appRow('remove'),
  bulk('run', 'Run action', <IconPlay />),
  {
    slot: 'list.bulkAction',
    list: 'devices',
    id: 'sync',
    order: ORDER.devicesBulkAction.sync,
    requires: editDevices,
    label: CORE_BULK_ACTION_MESSAGES.sync.defaultMessage as string,
    pendingLabel: CORE_BULK_ACTION_PENDING_MESSAGES.sync.defaultMessage as string,
    icon: <IconSync />,
    run: (devices, helpers) => DEVICES.get(helpers)?.bulk.sync(devices),
  },
  bulk('move', 'Change configuration', <IconSliders />),
  {
    slot: 'list.bulkAction',
    list: 'devices',
    id: 'export-csv',
    order: ORDER.devicesBulkAction.exportCsv,
    label: CORE_BULK_ACTION_MESSAGES['export-csv'].defaultMessage as string,
    icon: <IconDownload />,
    run: (devices, helpers) => DEVICES.get(helpers)?.bulk.exportCsv(devices),
  },
  bulk('delete', 'Delete', <IconTrash />, true),
];
