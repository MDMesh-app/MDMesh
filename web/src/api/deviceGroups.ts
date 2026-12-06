import { defineMessages } from 'react-intl';
import { ApiError, apiClient } from './client';

const messages = defineMessages({
  notEmpty: { id: 'devices.groups.notEmpty', defaultMessage: 'Move devices out of this group before deleting it.' },
  enrollmentDefault: { id: 'devices.groups.requiredDefault', defaultMessage: 'The enrollment group is required and cannot be deleted.' },
  duplicate: { id: 'devices.groups.duplicateName', defaultMessage: 'A group with this name already exists.' },
  invalidName: { id: 'devices.groups.invalidName', defaultMessage: 'Enter a group name of up to 100 characters.' },
  permission: { id: 'devices.groups.permissionDenied', defaultMessage: 'Your account cannot make this group change.' },
  failed: { id: 'devices.groups.changeFailed', defaultMessage: 'The group change could not be saved. Try again.' },
});

export interface DeviceGroup {
  id: number;
  name: string;
  enrollmentDefault?: boolean;
}

export const listDeviceGroups = (signal?: AbortSignal) =>
  apiClient.get<DeviceGroup[]>('/private/groups/search', signal);

export const saveDeviceGroup = (group: { id?: number; name: string }) =>
  apiClient.put('/private/groups', group);

export const deleteDeviceGroup = (id: number) => apiClient.del(`/private/groups/${id}`);

export function changeDeviceGroup(ids: number[], group: DeviceGroup, action: 'set' | 'clear') {
  return apiClient.post('/private/devices/groupBulk', { ids, groups: [{ id: group.id }], action });
}

export function deviceGroupError(error: unknown) {
  if (error instanceof ApiError) {
    switch (error.message) {
      case 'error.notempty.group': return messages.notEmpty;
      case 'error.group.enrollment.default': return messages.enrollmentDefault;
      case 'error.duplicate.group': return messages.duplicate;
      case 'error.group.name.invalid': return messages.invalidName;
      case 'error.permission.denied': return messages.permission;
    }
  }
  return messages.failed;
}
