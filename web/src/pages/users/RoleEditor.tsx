import { useState } from 'react';
import { FormattedMessage } from 'react-intl';
import { managementError, saveRole, type Permission, type UserRole } from '../../api/users';
import { Button, Callout, Checkbox, Collapse, Field, Input, Modal, SearchInput, Textarea } from '../../ui';

/** A permission's code as words: edit_devices reads "edit devices". */
const spoken = (p: Permission) => p.name.replace(/_/g, ' ');

export function RoleEditor({
  open = true,
  target,
  permissions,
  onClose,
  onSaved,
}: {
  /** False while it animates closed (the caller keeps it mounted). */
  open?: boolean;
  target: UserRole | 'new';
  permissions: Permission[];
  onClose: () => void;
  onSaved: () => void;
}) {
  const [draft, setDraft] = useState<UserRole>(
    target === 'new'
      ? { name: '', description: '', permissions: [] }
      : { ...target, permissions: target.permissions ?? [] },
  );
  const [q, setQ] = useState('');
  // Match what the list shows ("edit devices") as well as the code ("edit_devices").
  const query = q.trim().toLowerCase();
  const shown = permissions.filter((p) => `${spoken(p)} ${p.name}`.toLowerCase().includes(query));
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const submit = async () => {
    if (busy) return;
    setBusy(true);
    setError('');
    try {
      await saveRole(draft);
      onSaved();
    } catch (e) {
      setError(managementError(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal
      open={open}
      title={target === 'new' ? 'New role' : `Edit ${target.name}`}
      dismissOnBackdrop={false}
      description="Permission changes apply to every user with this role on their next server request."
      onClose={() => {
        if (!busy) onClose();
      }}
      footer={
        <>
          <Button size="lg" disabled={busy} onClick={onClose}>
            Cancel
          </Button>
          <Button size="lg" variant="primary" type="submit" form="role-form" pending={busy} pendingLabel="Saving">
            Save role
          </Button>
        </>
      }
    >
      <Collapse show={!!error}>
        {error && (
          <Callout tone="alert" role="alert">
            {error}
          </Callout>
        )}
      </Collapse>
      <form
        id="role-form"
        className="v2-users-form"
        onSubmit={(e) => {
          e.preventDefault();
          void submit();
        }}
      >
        <fieldset disabled={busy} className="v2-users-fields">
          <Field label="Role name">
            <Input
              value={draft.name}
              required
              maxLength={50}
              onChange={(e) => setDraft({ ...draft, name: e.target.value })}
            />
          </Field>
          <Field label="Description">
            <Textarea
              value={draft.description ?? ''}
              maxLength={1000}
              onChange={(e) => setDraft({ ...draft, description: e.target.value })}
            />
          </Field>
          <fieldset className="v2-users-scope">
            <legend>Permissions ({draft.permissions.length} selected)</legend>
            {permissions.length ? (
              <>
                <SearchInput
                  value={q}
                  onChange={setQ}
                  placeholder="Filter permissions"
                  aria-label="Filter permissions"
                />
                <div className="v2-users-choices">
                  {shown.map((p) => (
                    <Checkbox
                      key={p.id}
                      className="v2-users-choice"
                      checked={draft.permissions.some((v) => v.id === p.id)}
                      onChange={(e) =>
                        setDraft({
                          ...draft,
                          permissions: e.target.checked
                            ? [...draft.permissions, p]
                            : draft.permissions.filter((v) => v.id !== p.id),
                        })
                      }
                      label={
                        <span>
                          {spoken(p)} <span className="v2-users-choice__code">({p.name})</span>
                        </span>
                      }
                    />
                  ))}
                </div>
                {shown.length ? null : (
                  <p className="v2-users-help">
                    <FormattedMessage
                      id="users.role.permissions.noMatch"
                      defaultMessage="No permissions match “{query}”."
                      values={{ query: q.trim() }}
                    />
                  </p>
                )}
              </>
            ) : (
              <p className="v2-users-help">
                <FormattedMessage
                  id="users.role.permissions.none"
                  defaultMessage="The server sent no permissions to choose from. Reload the page to ask again."
                />
              </p>
            )}
          </fieldset>
        </fieldset>
      </form>
    </Modal>
  );
}
