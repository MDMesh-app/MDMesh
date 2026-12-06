import { defineMessages, useIntl } from 'react-intl';
import { useEffect, useState } from 'react';
import { deleteDeviceGroup, deviceGroupError, listDeviceGroups, saveDeviceGroup, type DeviceGroup } from '../../api/deviceGroups';
import { Badge, Button, Card, CardHeader, ErrorState, Field, Input, KeyValueList, Modal } from '../../ui';

const sharedMessages = defineMessages({
  deviceGroups: { id: "settings.deviceGroups.deviceGroups", defaultMessage: "Device groups" },
  newGroup: { id: "settings.deviceGroups.newGroup", defaultMessage: "New group" },
  enrollmentDefault: { id: "settings.deviceGroups.enrollmentDefault", defaultMessage: "Enrollment default" },
  rename: { id: "settings.deviceGroups.rename", defaultMessage: "Rename" },
  delete: { id: "settings.deviceGroups.delete", defaultMessage: "Delete", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." },
  renameGroup: { id: "settings.deviceGroups.renameGroup", defaultMessage: "Rename group" },
  cancel: { id: "settings.deviceGroups.cancel", defaultMessage: "Cancel" },
  deleteGroup: { id: "settings.deviceGroups.deleteGroup", defaultMessage: "Delete group", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." },
  saveGroup: { id: "settings.deviceGroups.saveGroup", defaultMessage: "Save group" },
  groupName: { id: "settings.deviceGroups.groupName", defaultMessage: "Group name" },
  onlyEmptyGroupsCanBe: { id: "settings.deviceGroups.onlyEmptyGroupsCanBe", defaultMessage: "Only empty groups can be deleted." },
});

export function DeviceGroupsSection({ id }: { id: string }) {
  const intl = useIntl();
  const [groups, setGroups] = useState<DeviceGroup[] | null>(null);
  const [revision, setRevision] = useState(0);
  const [loadFailed, setLoadFailed] = useState(false);
  const [edit, setEdit] = useState<{ id?: number; name: string } | null>(null);
  const [remove, setRemove] = useState<DeviceGroup | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    const controller = new AbortController();
    listDeviceGroups(controller.signal).then((items) => {
      if (controller.signal.aborted) return;
      setGroups(items);
      setLoadFailed(false);
    }).catch(() => { if (!controller.signal.aborted) setLoadFailed(true); });
    return () => controller.abort();
  }, [revision]);

  function openEditor(group: { id?: number; name: string }) {
    setError('');
    setEdit(group);
  }

  async function submit() {
    if (busy || (!edit && !remove)) return;
    setBusy(true);
    setError('');
    try {
      if (remove) await deleteDeviceGroup(remove.id);
      else if (edit) await saveDeviceGroup({ ...edit, name: edit.name.trim() });
      setEdit(null);
      setRemove(null);
      setRevision((value) => value + 1);
    } catch (failure) {
      setError(intl.formatMessage(deviceGroupError(failure)));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Card id={id} aria-labelledby={`${id}-title`} padding="rows" className="v2-settings-card">
      <CardHeader title={intl.formatMessage(sharedMessages.deviceGroups)} titleId={`${id}-title`} actions={
        <Button size="sm" onClick={() => openEditor({ name: '' })}>{intl.formatMessage(sharedMessages.newGroup)}</Button>
      } />
      {loadFailed ? <ErrorState thing="device groups" onRetry={() => setRevision((value) => value + 1)} /> : null}
      {groups ? <KeyValueList variant="rows" items={groups.map((group) => ({
        key: String(group.id),
        label: group.name,
        value: <>
          {group.enrollmentDefault ? <Badge tone="neutral">{intl.formatMessage(sharedMessages.enrollmentDefault)}</Badge> : null}{' '}
          <Button size="sm" onClick={() => openEditor(group)} aria-label={intl.formatMessage({ id: "settings.deviceGroups.renameName", defaultMessage: "Rename {name}" }, { name: group.name })}>{intl.formatMessage(sharedMessages.rename)}</Button>{' '}
          {!group.enrollmentDefault ? <Button size="sm" variant="danger" aria-label={intl.formatMessage({ id: "settings.deviceGroups.deleteName", defaultMessage: "Delete {name}", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." }, { name: group.name })}
            onClick={() => { setError(''); setRemove(group); }}>{intl.formatMessage(sharedMessages.delete)}</Button> : null}
        </>,
      }))} /> : null}
      <Modal open={edit !== null || remove !== null} title={remove ? intl.formatMessage({ id: "settings.deviceGroups.deleteName2", defaultMessage: "Delete {name}?", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." }, { name: remove.name }) : edit?.id ? intl.formatMessage(sharedMessages.renameGroup) : intl.formatMessage(sharedMessages.newGroup)}
        onClose={() => { if (!busy) { setEdit(null); setRemove(null); } }}
        footer={<>
          <Button disabled={busy} onClick={() => { setEdit(null); setRemove(null); }}>{intl.formatMessage(sharedMessages.cancel)}</Button>
          <Button variant={remove ? 'danger-primary' : 'primary'} disabled={busy || (!remove && !edit?.name.trim())}
            onClick={() => void submit()}>{remove ? intl.formatMessage(sharedMessages.deleteGroup) : intl.formatMessage(sharedMessages.saveGroup)}</Button>
        </>}>
        {edit ? <Field label={intl.formatMessage(sharedMessages.groupName)}>
          <Input maxLength={100} value={edit.name} onChange={(event) => setEdit({ ...edit, name: event.target.value })} />
        </Field> : <p>{intl.formatMessage(sharedMessages.onlyEmptyGroupsCanBe)}</p>}
        {error ? <p role="alert">{error}</p> : null}
      </Modal>
    </Card>
  );
}
