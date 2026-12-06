import { defineMessages, useIntl } from 'react-intl';
import { useEffect, useState } from 'react';
import { changeDeviceGroup, deviceGroupError, listDeviceGroups, type DeviceGroup } from '../api/deviceGroups';
import { Button, ErrorState, Field, Modal, Select } from '../ui';

const sharedMessages = defineMessages({
  changeDeviceGroups: { id: "devices.groupMembership.changeDeviceGroups", defaultMessage: "Change device groups" },
  cancel: { id: "devices.groupMembership.cancel", defaultMessage: "Cancel" },
  applyGroupChange: { id: "devices.groupMembership.applyGroupChange", defaultMessage: "Apply group change" },
  action: { id: "devices.groupMembership.action", defaultMessage: "Action" },
  addToGroup: { id: "devices.groupMembership.addToGroup", defaultMessage: "Add to group" },
  removeFromGroup: { id: "devices.groupMembership.removeFromGroup", defaultMessage: "Remove from group" },
  group: { id: "devices.groupMembership.group", defaultMessage: "Group" },
  chooseAGroup: { id: "devices.groupMembership.chooseAGroup", defaultMessage: "Choose a group" },
});

export function DeviceGroupMembershipModal({ open, ids, onClose, onDone }: {
  open: boolean;
  ids: number[];
  onClose: () => void;
  onDone: () => Promise<void>;
}) {
  const intl = useIntl();
  const [groups, setGroups] = useState<DeviceGroup[]>([]);
  const [groupId, setGroupId] = useState('');
  const [action, setAction] = useState<'set' | 'clear'>('set');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [retry, setRetry] = useState(0);
  const [loadFailed, setLoadFailed] = useState(false);

  useEffect(() => {
    if (!open) return;
    const controller = new AbortController();
    listDeviceGroups(controller.signal).then((items) => {
      if (controller.signal.aborted) return;
      setGroups(items);
      setLoadFailed(false);
    }).catch(() => { if (!controller.signal.aborted) setLoadFailed(true); });
    return () => controller.abort();
  }, [open, retry]);

  const group = groups.find(({ id }) => String(id) === groupId);
  async function submit() {
    if (!group || busy) return;
    setBusy(true);
    setError('');
    try {
      await changeDeviceGroup(ids, group, action);
      onClose();
      await onDone();
    } catch (failure) {
      setError(intl.formatMessage(deviceGroupError(failure)));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal open={open} title={intl.formatMessage(sharedMessages.changeDeviceGroups)} onClose={() => { if (!busy) onClose(); }}
      description={intl.formatMessage({ id: "devices.groupMembership.countSelectedADeviceWith", defaultMessage: "{count} selected. A device with no remaining groups returns to its enrollment group." }, { count: ids.length })}
      footer={<>
        <Button disabled={busy} onClick={onClose}>{intl.formatMessage(sharedMessages.cancel)}</Button>
        <Button variant="primary" disabled={!group || busy} onClick={() => void submit()}>{intl.formatMessage(sharedMessages.applyGroupChange)}</Button>
      </>}>
      {loadFailed ? <ErrorState thing="device groups" onRetry={() => setRetry((value) => value + 1)} /> : null}
      <Field label={intl.formatMessage(sharedMessages.action)}>
        <Select value={action} onChange={(event) => setAction(event.target.value === 'clear' ? 'clear' : 'set')}>
          <option value="set">{intl.formatMessage(sharedMessages.addToGroup)}</option>
          <option value="clear">{intl.formatMessage(sharedMessages.removeFromGroup)}</option>
        </Select>
      </Field>
      <Field label={intl.formatMessage(sharedMessages.group)}>
        <Select value={groupId} onChange={(event) => setGroupId(event.target.value)}>
          <option value="">{intl.formatMessage(sharedMessages.chooseAGroup)}</option>
          {groups.map(({ id, name }) => <option key={id} value={id}>{name}</option>)}
        </Select>
      </Field>
      {error ? <p role="alert">{error}</p> : null}
    </Modal>
  );
}
