// Shared command confirmation & parameter dialog (used by DeviceDetailPage, DevicesPage row actions, and
// DeviceInspectorDrawer) so every single-device disruptive/destructive command obeys the exact same safety invariant.
import { useEffect, useId, useState } from 'react';
import { defineMessages, FormattedMessage, useIntl, type NoMessageValues } from 'react-intl';
import type { CommandTemplateExt } from '../api/commands';
import type { DeviceView } from '../api/devices';
import {
  formatQuietOpeningTime,
  nextScheduleBoundaryMs,
  scheduleDelayFor,
  scheduleDelaySeverity,
} from '../data/fleetHealth';
import { Button } from './Button';
import { Callout } from './Card';
import { Field } from './Field';
import { IconWarning } from './icons';
import { Input } from './Input';
import { Modal } from './Modal';

const messages = defineMessages<
  Record<'devicePrefix' | 'cancel' | 'send' | 'sending' | 'interruptsWarning' | 'scheduleOpeningGrace', NoMessageValues> & {
    scheduleDelay: { time: string };
    scheduleExpiresBeforeOpen: { time: string };
  }
>({
  devicePrefix: { id: 'ui.actionDialog.devicePrefix', defaultMessage: 'Device' },
  cancel: { id: 'ui.actionDialog.cancel', defaultMessage: 'Cancel' },
  send: { id: 'ui.actionDialog.send', defaultMessage: 'Send' },
  sending: { id: 'ui.actionDialog.sending', defaultMessage: 'Sending' },
  interruptsWarning: {
    id: 'ui.actionDialog.interruptsWarning',
    defaultMessage: 'This interrupts whoever is using the device.',
  },
  scheduleDelay: {
    id: 'ui.actionDialog.scheduleDelay',
    defaultMessage:
      'Outside connectivity schedule: this device will not pick up the command until its window opens around {time}, or at its next safety check-in.',
  },
  scheduleExpiresBeforeOpen: {
    id: 'ui.actionDialog.scheduleExpiresBeforeOpen',
    defaultMessage:
      'This command expires after 60 minutes, before the connectivity window opens around {time}. It will expire undelivered unless the device checks in early.',
  },
  scheduleOpeningGrace: {
    id: 'ui.actionDialog.scheduleOpeningGrace',
    defaultMessage:
      'Waiting for check-in: the connectivity window just opened and this device has not checked in yet. It will pick up the command once it connects.',
  },
});

export type ActionDialogDevice = Pick<DeviceView, 'number' | 'description'> & {
  quietFrom?: number | null;
  quietUntil?: number | null;
  lastUpdate?: number;
};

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
  now,
  onCancel,
  onSend,
}: {
  open?: boolean;
  template: CommandTemplateExt;
  /** Named in the dialog, so a confirmation always says which device it goes to. */
  device: ActionDialogDevice;
  busy: boolean;
  now?: number;
  onCancel: () => void;
  onSend: (values: Record<string, string>) => void;
}) {
  const intl = useIntl();
  const [values, setValues] = useState<Record<string, string>>({});
  const [confirmText, setConfirmText] = useState('');
  const [clockNow, setClockNow] = useState<number>(() => Date.now());
  const formId = useId();
  const t = template;
  const dialogTitle = t.titleMessage ? intl.formatMessage(t.titleMessage) : (t.title ?? t.label);
  const typeToConfirm = t.confirm === 'type-to-confirm';
  const canSend = typeToConfirm
    ? confirmText === 'WIPE'
    : !t.params?.some((p) => p.required && !values[p.key]);
  const hasInputs = (t.params?.length ?? 0) > 0 || typeToConfirm;
  const irreversible = t.group === 'destructive';

  // Refresh the clock when the dialog opens or schedule bounds change, and schedule a timer for the next
  // quietFrom / quietUntil / opening-grace transition so warnings update live while the dialog stays open.
  useEffect(() => {
    if (!open || now !== undefined) return;
    setClockNow(Date.now());
  }, [open, now, device.quietFrom, device.quietUntil, device.lastUpdate]);

  useEffect(() => {
    if (!open || now !== undefined) return;
    const boundary = nextScheduleBoundaryMs(device, clockNow, t.request.type);
    if (boundary === null) return;
    const waitMs = Math.max(10, boundary - Date.now() + 25);
    const id = window.setTimeout(() => setClockNow(Date.now()), waitMs);
    return () => window.clearTimeout(id);
  }, [open, now, clockNow, device, t.request.type]);

  const effectiveNow = now ?? clockNow;
  const delay = scheduleDelayFor(device, t.request.type, effectiveNow);
  const submit = () => {
    if (!open || busy || !canSend) return;
    const freshNow = now ?? Date.now();
    const freshDelay = scheduleDelayFor(device, t.request.type, freshNow);
    if (scheduleDelaySeverity(freshDelay) > scheduleDelaySeverity(delay)) {
      setClockNow(freshNow);
      return;
    }
    onSend(values);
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
      {delay ? (
        <Callout tone="warn" role="alert" icon={<IconWarning size={16} />}>
          {delay.kind === 'openingGrace'
            ? intl.formatMessage(messages.scheduleOpeningGrace)
            : delay.expiresBeforeOpening
              ? intl.formatMessage(messages.scheduleExpiresBeforeOpen, {
                  time: formatQuietOpeningTime(intl, delay.quietUntil, effectiveNow),
                })
              : intl.formatMessage(messages.scheduleDelay, {
                  time: formatQuietOpeningTime(intl, delay.quietUntil, effectiveNow),
                })}
        </Callout>
      ) : null}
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
