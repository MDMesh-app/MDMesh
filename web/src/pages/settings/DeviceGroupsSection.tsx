import { useEffect, useState } from 'react';
import { deleteDeviceGroup, deviceGroupError, listDeviceGroups, saveDeviceGroup, type DeviceGroup } from '../../api/deviceGroups';
import { Badge, Button, Card, CardHeader, ErrorState, Field, Input, KeyValueList, Modal } from '../../ui';

export function DeviceGroupsSection({ id }: { id: string }) {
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
      setError(deviceGroupError(failure));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Card id={id} aria-labelledby={`${id}-title`} padding="rows" className="v2-settings-card">
      <CardHeader title="Device groups" titleId={`${id}-title`} actions={
        <Button size="sm" onClick={() => openEditor({ name: '' })}>New group</Button>
      } />
      {loadFailed ? <ErrorState thing="device groups" onRetry={() => setRevision((value) => value + 1)} /> : null}
      {groups ? <KeyValueList variant="rows" items={groups.map((group) => ({
        key: String(group.id),
        label: group.name,
        value: <>
          {group.enrollmentDefault ? <Badge tone="neutral">Enrollment default</Badge> : null}{' '}
          <Button size="sm" onClick={() => openEditor(group)} aria-label={`Rename ${group.name}`}>Rename</Button>{' '}
          {!group.enrollmentDefault ? <Button size="sm" variant="danger" aria-label={`Delete ${group.name}`}
            onClick={() => { setError(''); setRemove(group); }}>Delete</Button> : null}
        </>,
      }))} /> : null}
      <Modal open={edit !== null || remove !== null} title={remove ? `Delete ${remove.name}?` : edit?.id ? 'Rename group' : 'New group'}
        onClose={() => { if (!busy) { setEdit(null); setRemove(null); } }}
        footer={<>
          <Button disabled={busy} onClick={() => { setEdit(null); setRemove(null); }}>Cancel</Button>
          <Button variant={remove ? 'danger-primary' : 'primary'} disabled={busy || (!remove && !edit?.name.trim())}
            onClick={() => void submit()}>{remove ? 'Delete group' : 'Save group'}</Button>
        </>}>
        {edit ? <Field label="Group name">
          <Input maxLength={100} value={edit.name} onChange={(event) => setEdit({ ...edit, name: event.target.value })} />
        </Field> : <p>Only empty groups can be deleted.</p>}
        {error ? <p role="alert">{error}</p> : null}
      </Modal>
    </Card>
  );
}
