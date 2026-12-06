import { ApiError, apiClient } from './client';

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

export function deviceGroupError(error: unknown): string {
  if (error instanceof ApiError) {
    switch (error.message) {
      case 'error.notempty.group': return 'Move devices out of this group before deleting it.';
      case 'error.group.enrollment.default': return 'The enrollment group is required and cannot be deleted.';
      case 'error.duplicate.group': return 'A group with this name already exists.';
      case 'error.group.name.invalid': return 'Enter a group name of up to 100 characters.';
      case 'error.permission.denied': return 'Your account cannot make this group change.';
    }
  }
  return 'The group change could not be saved. Try again.';
}
