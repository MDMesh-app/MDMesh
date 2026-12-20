// Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
import { useCallback, useEffect, useState } from 'react';
import { defineMessages, useIntl } from 'react-intl';
import {
  getNewDevicesSetting,
  listConfigurationNames,
  setNewDevicesConfiguration,
  type ConfigurationSummary,
  type NewDevicesSetting,
} from '../../api/configurations';
import { ApiError } from '../../api/client';
import { apiErrorText } from '../../api/errorText';
import { CORE_ACTION_ACCESS } from '../../ext/core/access';
import { usePermission } from '../../ext/permissions';
import { Button, LinkButton, Modal, Select, Skeleton } from '../../ui';

/**
 * What earlier consoles kept in this browser as Enroll's pre-selected configuration. The server's configuration for
 * new devices replaces it: Settings offers it until it is used or dismissed, then forgets it.
 */
const OLD_PICK_KEY = 'mdmesh-default-config';

const messages = defineMessages({
  label: { id: 'settings.newDevices.label', defaultMessage: 'Configuration for new devices' },
  help: {
    id: 'settings.newDevices.help',
    defaultMessage: 'Codes made with the server default on Enroll, including ones already shared, enroll into this.',
  },
  several: {
    id: 'settings.newDevices.several',
    defaultMessage: 'An install with several customers has none: codes must name a configuration.',
  },
  none: { id: 'settings.newDevices.none', defaultMessage: 'None (codes must name a configuration)' },
  failed: { id: 'settings.newDevices.failed', defaultMessage: 'Couldn’t load it.' },
  retry: { id: 'settings.newDevices.retry', defaultMessage: 'Retry' },
  dismiss: { id: 'settings.newDevices.oldPick.dismiss', defaultMessage: 'Dismiss' },
  clearTitle: { id: 'settings.newDevices.clear.title', defaultMessage: 'Clear the configuration for new devices?' },
  clear: { id: 'settings.newDevices.clear', defaultMessage: 'Clear and stop these codes' },
  cancel: { id: 'settings.newDevices.clear.cancel', defaultMessage: 'Cancel' },
});

const codesText = defineMessages<{ codes: { codes: number } }>({
  codes: {
    id: 'settings.newDevices.clear.codes',
    defaultMessage:
      '{codes, plural, one {# live code uses} other {# live codes use}} the server default and will stop working.',
  },
});

const oldPickText = defineMessages<{ said: { name: string }; use: { name: string } }>({
  said: {
    id: 'settings.newDevices.oldPick',
    defaultMessage: 'This browser used to pre-select {name} on Enroll.',
  },
  use: { id: 'settings.newDevices.oldPick.use', defaultMessage: 'Use {name} for new devices' },
});

function readOldPick(): string {
  try {
    return localStorage.getItem(OLD_PICK_KEY) ?? '';
  } catch {
    return '';
  }
}

/**
 * Settings → Enrollment: the configuration for new devices (SettingsResource GET and PUT /newDevices). Read by those
 * who may set it (settings) or enroll (edit_devices), set only by the first.
 */
export function NewDevicesPref() {
  const intl = useIntl();
  const canSet = usePermission(CORE_ACTION_ACCESS.setNewDevices);
  const canEnroll = usePermission(CORE_ACTION_ACCESS.editDevices);
  const [setting, setSetting] = useState<NewDevicesSetting | null>(null);
  const [configs, setConfigs] = useState<Pick<ConfigurationSummary, 'id' | 'name'>[]>([]);
  const [failed, setFailed] = useState(false);
  const [retry, setRetry] = useState(0);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [oldPick, setOldPick] = useState(readOldPick);
  // Live codes made with the default that clearing it would stop, while that is asked.
  const [codes, setCodes] = useState<number | null>(null);

  useEffect(() => {
    if (!canSet && !canEnroll) return;
    const ctl = new AbortController();
    Promise.all([getNewDevicesSetting(ctl.signal), listConfigurationNames()]).then(
      ([s, list]) => {
        if (ctl.signal.aborted) return;
        setSetting(s ?? null);
        setFailed(!s);
        setConfigs([...(list ?? [])].sort((a, b) => a.name.localeCompare(b.name)));
      },
      () => !ctl.signal.aborted && setFailed(true),
    );
    return () => ctl.abort();
  }, [canSet, canEnroll, retry]);

  const forgetOldPick = useCallback(() => {
    try {
      localStorage.removeItem(OLD_PICK_KEY);
    } catch {
      /* storage unavailable */
    }
    setOldPick('');
  }, []);

  // The browser's old pick, when it still names a configuration and the server has another one.
  const oldName =
    setting?.available && oldPick !== String(setting.configurationId ?? '')
      ? configs.find((c) => String(c.id) === oldPick)?.name
      : undefined;
  useEffect(() => {
    if (setting && oldPick && !oldName) forgetOldPick();
  }, [setting, oldPick, oldName, forgetOldPick]);

  async function choose(value: string, stopCodes = false) {
    // One at a time: another choice (the select, or the browser's old pick) waits for this one.
    if (saving) return;
    setSaving(true);
    setError(null);
    try {
      await setNewDevicesConfiguration(value ? Number(value) : null, stopCodes);
      setCodes(null);
      setSetting(await getNewDevicesSetting());
      if (value === oldPick) forgetOldPick();
    } catch (e) {
      if (e instanceof ApiError && e.message === 'error.enrollment.default.codes') setCodes(Number(e.data));
      else {
        setCodes(null);
        setError(apiErrorText(e));
      }
    } finally {
      setSaving(false);
    }
  }

  if (!canSet && !canEnroll) return null;
  const current = setting?.configurationId ?? null;
  // One this user may not use still shows by its name.
  const hidden = current != null && !configs.some((c) => c.id === current);
  let help = intl.formatMessage(messages.help);
  if (setting && !setting.available) help = intl.formatMessage(messages.several);
  return (
    <div className="v2-settings-pref">
      <div className="v2-settings-pref__text">
        <span id="v2-settings-new-devices" className="v2-settings-pref__label">
          {intl.formatMessage(messages.label)}
        </span>
        <span id="v2-settings-new-devices-help" className="v2-settings-pref__help">
          {failed ? (
            <>
              {intl.formatMessage(messages.failed)}{' '}
              <LinkButton tone="inline" onClick={() => setRetry((r) => r + 1)}>
                {intl.formatMessage(messages.retry)}
              </LinkButton>
            </>
          ) : (
            help
          )}
          {error ? <span role="alert"> {error}</span> : null}
          {oldName ? (
            <span>
              {' '}
              {intl.formatMessage(oldPickText.said, { name: oldName })}{' '}
              {canSet ? (
                <LinkButton tone="inline" onClick={() => void choose(oldPick)}>
                  {intl.formatMessage(oldPickText.use, { name: oldName })}
                </LinkButton>
              ) : null}{' '}
              <LinkButton tone="inline" onClick={forgetOldPick}>
                {intl.formatMessage(messages.dismiss)}
              </LinkButton>
            </span>
          ) : null}
        </span>
      </div>
      {/* Until the server answers, no choice is shown: a placeholder while it loads, nothing when it couldn't. */}
      {!setting ? (
        failed ? null : <Skeleton className="v2-settings-pref__select" height="control" />
      ) : !setting.available ? null : (
        <Select
          className="v2-settings-pref__select"
          aria-labelledby="v2-settings-new-devices"
          aria-describedby="v2-settings-new-devices-help"
          value={current == null ? '' : String(current)}
          // Not disabled while a choice saves (choose ignores another then): focus must stay on it so the question
          // about live codes can return it there, and a disabled control would drop it to the page.
          onChange={(e) => void choose(e.target.value)}
          aria-busy={saving || undefined}
          disabled={!canSet}
        >
          <option value="">{intl.formatMessage(messages.none)}</option>
          {hidden ? <option value={String(current)}>{setting?.name ?? String(current)}</option> : null}
          {configs.map((c) => (
            <option key={c.id} value={String(c.id)}>
              {c.name}
            </option>
          ))}
        </Select>
      )}
      <Modal
        open={codes != null}
        onClose={() => !saving && setCodes(null)}
        role="alertdialog"
        size="sm"
        title={intl.formatMessage(messages.clearTitle)}
        description={intl.formatMessage(codesText.codes, { codes: codes ?? 0 })}
        footer={
          <>
            <Button size="lg" onClick={() => setCodes(null)} disabled={saving}>
              {intl.formatMessage(messages.cancel)}
            </Button>
            <Button size="lg" variant="danger" onClick={() => void choose('', true)} pending={saving}>
              {intl.formatMessage(messages.clear)}
            </Button>
          </>
        }
      />
    </div>
  );
}
