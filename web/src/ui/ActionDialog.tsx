// Shared command confirmation & parameter dialog (used by DeviceDetailPage, DevicesPage row actions, and
// DeviceInspectorDrawer) so every single-device disruptive/destructive command obeys the exact same safety invariant.
import { useId, useState } from 'react';
import { defineMessages, FormattedMessage, useIntl, type NoMessageValues } from 'react-intl';
import type { CommandTemplateExt } from '../api/commands';
import type { DeviceView } from '../api/devices';
import { Button } from './Button';
import { Callout } from './Card';
import { Field } from './Field';
import { IconWarning } from './icons';
import { Input } from './Input';
import { Modal } from './Modal';

const messages = defineMessages<
  Record<'devicePrefix' | 'cancel' | 'send' | 'sending' | 'interruptsWarning', NoMessageValues>
>({
  devicePrefix: { id: 'ui.actionDialog.devicePrefix', defaultMessage: 'Device' },
  cancel: { id: 'ui.actionDialog.cancel', defaultMessage: 'Cancel' },
  send: { id: 'ui.actionDialog.send', defaultMessage: 'Send' },
  sending: { id: 'ui.actionDialog.sending', defaultMessage: 'Sending' },
  interruptsWarning: {
    id: 'ui.actionDialog.interruptsWarning',
    defaultMessage: 'This interrupts whoever is using the device.',
  },
});

/** "WH-SCAN-07 · Warehouse scanner": which device a dialog acts on. */
export function DialogTarget({ device }: { device: Pick<DeviceView, 'number' | 'description'> }) {
  const intl = useIntl();
  const deviceLabel = (
    <>
      {intl.formatMessage(messages.devicePrefix)} <strong>{device.number}</strong>
    </>
  );
  return (
    <p className="v2-device-target">
      {device.description ? (
        <FormattedMessage
          id="ui.actionDialog.targetWithDesc"
          defaultMessage="{device} · {description}"
          values={{ device: deviceLabel, description: device.description }}
        />
      ) : (
        deviceLabel
      )}
    </p>
  );
}

/**
 * Asks for a command's inputs or confirmation. The confirm button says the verb ("Reboot", "Factory reset"), never
 * "Confirm": solid red for what can't be undone (the destructive group), the normal primary otherwise. Keep it
 * mounted with `open` (and its template from useStickyValue) so it animates closed.
 */
export function ActionDialog({
  open = true,
  template,
  device,
  busy,
  onCancel,
  onSend,
}: {
  open?: boolean;
  template: CommandTemplateExt;
  /** Named in the dialog, so a confirmation always says which device it goes to. */
  device: Pick<DeviceView, 'number' | 'description'>;
  busy: boolean;
  onCancel: () => void;
  onSend: (values: Record<string, string>) => void;
}) {
  const intl = useIntl();
  const [values, setValues] = useState<Record<string, string>>({});
  const [confirmText, setConfirmText] = useState('');
  const formId = useId();
  const t = template;
  const dialogTitle = t.titleMessage ? intl.formatMessage(t.titleMessage) : (t.title ?? t.label);
  const typeToConfirm = t.confirm === 'type-to-confirm';
  const canSend = typeToConfirm
    ? confirmText === 'WIPE'
    : !t.params?.some((p) => p.required && !values[p.key]);
  const hasInputs = (t.params?.length ?? 0) > 0 || typeToConfirm;
  const irreversible = t.group === 'destructive';
  const submit = () => {
    if (open && !busy && canSend) onSend(values);
  };
  // Escape asks before typed input is lost. While a send runs the dialog can't close: closing would hide its outcome.
  const typed = confirmText !== '' || Object.values(values).some(Boolean);

  return (
    <Modal
      open={open}
      size="sm"
      role={t.danger ? 'alertdialog' : 'dialog'}
      title={dialogTitle}
      description={t.description}
      onClose={busy ? () => undefined : onCancel}
      dismissOnBackdrop={!hasInputs}
      dirty={typed && !busy}
      footer={
        <>
          <Button size="lg" disabled={busy} onClick={onCancel}>
            {intl.formatMessage(messages.cancel)}
          </Button>
          <Button
            size="lg"
            variant={irreversible ? 'danger-primary' : 'primary'}
            disabled={!canSend}
            pending={busy}
            pendingLabel={intl.formatMessage(messages.sending)}
            onClick={hasInputs ? undefined : submit}
            form={hasInputs ? formId : undefined}
            type={hasInputs ? 'submit' : 'button'}
          >
            {t.danger ? t.label : intl.formatMessage(messages.send)}
          </Button>
        </>
      }
    >
      <DialogTarget device={device} />
      {hasInputs ? (
        <form
          id={formId}
          className="v2-device-actionform"
          onSubmit={(e) => {
            e.preventDefault();
            submit();
          }}
        >
          {t.params?.map((p) => (
            <Field key={p.key} label={p.label}>
              <Input
                type={p.kind === 'password' ? 'password' : p.kind === 'number' ? 'number' : 'text'}
                autoComplete={p.kind === 'password' ? 'new-password' : 'off'}
                placeholder={p.placeholder}
                required={p.required}
                value={values[p.key] ?? ''}
                onChange={(e) => setValues((v) => ({ ...v, [p.key]: e.target.value }))}
              />
            </Field>
          ))}
          {typeToConfirm ? (
            <Field
              label={
                <FormattedMessage
                  id="ui.actionDialog.typeWipeConfirm"
                  defaultMessage="Type <b>WIPE</b> to confirm"
                  values={{ b: (chunks) => <strong>{chunks}</strong> }}
                />
              }
            >
              <Input value={confirmText} autoComplete="off" spellCheck={false} onChange={(e) => setConfirmText(e.target.value)} />
            </Field>
          ) : null}
        </form>
      ) : t.danger ? (
        <Callout tone="warn" icon={<IconWarning size={16} />}>
          {intl.formatMessage(messages.interruptsWarning)}
        </Callout>
      ) : null}
    </Modal>
  );
}
