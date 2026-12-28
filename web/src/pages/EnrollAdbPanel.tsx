import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { FormattedMessage, defineMessage, defineMessages, useIntl } from 'react-intl';
import type { Configuration } from '../api/configurations';
import {
  DEFAULT_APK_FILENAME,
  buildAdbCommands,
  readUsbDebuggingState,
} from '../enroll/adbCommands';
import {
  Button,
  Callout,
  IconCheck,
  IconCopy,
  IconInfo,
  IconSync,
  IconWarning,
  KeyValueList,
  Skeleton,
  useToast,
  type KeyValueItem,
} from '../ui';

const messages = defineMessages({
  intro: {
    id: 'enroll.adb.intro',
    defaultMessage:
      'For devices without a QR scanner (such as an AOSP board, signage player, or emulator). Start with a fresh or factory-reset device with no accounts, turn on USB debugging, and run these commands in order.',
  },
  step1Title: {
    id: 'enroll.adb.step1.title',
    defaultMessage: 'Install the agent APK',
  },
  step1Download: {
    id: 'enroll.adb.step1.download',
    defaultMessage: 'Download agent APK',
  },
  step2Title: {
    id: 'enroll.adb.step2.title',
    defaultMessage: 'Grant Device Owner',
  },
  step3Title: {
    id: 'enroll.adb.step3.title',
    defaultMessage: 'Trigger enrollment',
  },
  copy: {
    id: 'enroll.adb.copy',
    defaultMessage: 'Copy',
  },
  copied: {
    id: 'enroll.adb.copied',
    defaultMessage: 'Copied',
  },
  pressCtrlC: {
    id: 'enroll.adb.pressCtrlC',
    defaultMessage: 'Press Ctrl+C',
  },
  copiedLive: {
    id: 'enroll.adb.copiedLive',
    defaultMessage: 'Copied to the clipboard',
  },
  manualLive: {
    id: 'enroll.adb.manualLive',
    defaultMessage: 'Selected. Press Control+C to copy.',
  },
  copyAll: {
    id: 'enroll.adb.copyAll',
    defaultMessage: 'Copy all commands',
  },
  copyAllToastTitle: {
    id: 'enroll.adb.copyAll.toastTitle',
    defaultMessage: 'Commands copied',
  },
  copyAllToastBody: {
    id: 'enroll.adb.copyAll.toastBody',
    defaultMessage: 'All three ADB enrollment commands copied to clipboard.',
  },
  copyAllUnavailableTitle: {
    id: 'enroll.adb.copyAll.unavailableTitle',
    defaultMessage: 'Clipboard unavailable',
  },
  copyAllUnavailableBody: {
    id: 'enroll.adb.copyAll.unavailableBody',
    defaultMessage: 'Copy each command above instead.',
  },
  copyAllUnavailableLive: {
    id: 'enroll.adb.copyAll.unavailableLive',
    defaultMessage: 'Clipboard unavailable. Copy each command above instead.',
  },
  copyStepToastTitle: {
    id: 'enroll.adb.copyStep.toastTitle',
    defaultMessage: 'Command copied',
  },
  newToken: {
    id: 'enroll.adb.newToken',
    defaultMessage: 'New token',
  },
  makingToken: {
    id: 'enroll.adb.makingToken',
    defaultMessage: 'Making a token',
  },
  expired: {
    id: 'enroll.adb.expired',
    defaultMessage: 'This token has expired.',
  },
  noToken: {
    id: 'enroll.adb.noToken',
    defaultMessage: 'No token yet.',
  },
  expectedTitle: {
    id: 'enroll.adb.expected.title',
    defaultMessage: 'Expected broadcast output',
  },
  usbUnknown: {
    id: 'enroll.adb.usbDebugging.unknown',
    defaultMessage:
      'Choose a configuration above to see its USB debugging policy. Turn USB debugging off on the device after enrolling unless the configuration blocks it.',
  },
});

const copyStepAria = defineMessage<{ action: string; step: string }>({
  id: 'enroll.adb.copyStep.aria',
  defaultMessage: '{action}: {step}',
});

const copyStepToastBody = defineMessage<{ step: string }>({
  id: 'enroll.adb.copyStep.toastBody',
  defaultMessage: '{step} command copied to clipboard.',
});

const usbBlockMessage = defineMessage<{ name: string }>({
  id: 'enroll.adb.usbDebugging.block',
  defaultMessage:
    '{name} blocks USB debugging once applied: active ADB sessions disconnect immediately and cannot reconnect over USB.',
});

const usbOnMessage = defineMessage<{ name: string }>({
  id: 'enroll.adb.usbDebugging.on',
  defaultMessage:
    '{name} keeps USB debugging on after enrollment. Use this for test devices rather than production fleets.',
});

const usbUnmanagedMessage = defineMessage<{ name: string }>({
  id: 'enroll.adb.usbDebugging.unmanaged',
  defaultMessage:
    'USB debugging is not managed by {name}, so it stays in its current state after enrollment. Turn USB debugging off on the device, or set USB debugging to Block in this configuration for production fleets.',
});

type CopyState = 'idle' | 'copied' | 'manual';
type CopyAllState = 'idle' | 'copied' | 'unavailable';

interface CommandStepProps {
  index: number;
  title: string;
  command: string;
  extra?: ReactNode;
  onCopied: () => void;
}

function CommandStep({ index, title, command, extra, onCopied }: CommandStepProps) {
  const intl = useIntl();
  const codeRef = useRef<HTMLElement>(null);
  const [state, setState] = useState<CopyState>('idle');

  useEffect(() => {
    if (state === 'idle') return;
    const t = setTimeout(() => setState('idle'), 2500);
    return () => clearTimeout(t);
  }, [state]);

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(command);
      setState('copied');
      onCopied();
    } catch {
      if (codeRef.current) window.getSelection()?.selectAllChildren(codeRef.current);
      setState('manual');
    }
  };

  const actionLabel =
    state === 'copied'
      ? intl.formatMessage(messages.copied)
      : state === 'manual'
        ? intl.formatMessage(messages.pressCtrlC)
        : intl.formatMessage(messages.copy);

  return (
    <li className="v2-enroll__adbstep">
      <div className="v2-enroll__adbhead">
        <div className="v2-enroll__adbtitle">
          <span className="v2-enroll__adbnum" aria-hidden="true">
            {index}
          </span>
          <span className="v2-enroll__adblabel">{title}</span>
          {extra}
        </div>
        <Button
          size="sm"
          icon={state === 'copied' ? <IconCheck size={14} /> : <IconCopy size={14} />}
          aria-label={intl.formatMessage(copyStepAria, { action: actionLabel, step: title })}
          onClick={() => void copy()}
        >
          {actionLabel}
        </Button>
      </div>
      <pre className="v2-enroll__adbcode">
        <code ref={codeRef}>{command}</code>
      </pre>
      <span className="v2-visually-hidden" aria-live="polite">
        {state === 'copied'
          ? intl.formatMessage(messages.copiedLive)
          : state === 'manual'
            ? intl.formatMessage(messages.manualLive)
            : ''}
      </span>
    </li>
  );
}

export interface EnrollAdbPanelProps {
  token: string | null;
  expired: boolean;
  busy: boolean;
  agentPackage: string;
  serverUrl: string;
  apkUrl: string;
  noAgent: boolean;
  config: Pick<Configuration, 'name' | 'policies'> | null;
  configName: string;
  facts: KeyValueItem[];
  onNewToken: () => void;
}

/** ADB Device-Owner enrollment tab inside EnrollPage. */
export function EnrollAdbPanel({
  token,
  expired,
  busy,
  agentPackage,
  serverUrl,
  apkUrl,
  noAgent,
  config,
  configName,
  facts,
  onNewToken,
}: EnrollAdbPanelProps) {
  const intl = useIntl();
  const toast = useToast();
  const [copyAllState, setCopyAllState] = useState<CopyAllState>('idle');

  useEffect(() => {
    if (copyAllState === 'idle') return;
    const t = setTimeout(() => setCopyAllState('idle'), 2500);
    return () => clearTimeout(t);
  }, [copyAllState]);

  const commands = useMemo(
    () =>
      token && !expired
        ? buildAdbCommands({
            agentPackage,
            serverUrl,
            token,
          })
        : null,
    [token, expired, agentPackage, serverUrl],
  );

  const usbState = readUsbDebuggingState(config);
  const name = config?.name ?? configName;

  const copyAll = async () => {
    if (!commands) return;
    try {
      await navigator.clipboard.writeText(commands.all);
      setCopyAllState('copied');
      toast.push(
        'ok',
        intl.formatMessage(messages.copyAllToastTitle),
        intl.formatMessage(messages.copyAllToastBody),
      );
    } catch {
      setCopyAllState('unavailable');
      toast.push(
        'warn',
        intl.formatMessage(messages.copyAllUnavailableTitle),
        intl.formatMessage(messages.copyAllUnavailableBody),
      );
    }
  };

  const usbNotice =
    usbState === 'block' ? (
      <Callout tone="warn" icon={<IconWarning size={16} />}>
        {intl.formatMessage(usbBlockMessage, { name })}
      </Callout>
    ) : usbState === 'on' ? (
      <Callout tone="info" icon={<IconInfo size={16} />}>
        {intl.formatMessage(usbOnMessage, { name })}
      </Callout>
    ) : usbState === 'unmanaged' ? (
      <Callout tone="info" icon={<IconInfo size={16} />}>
        {intl.formatMessage(usbUnmanagedMessage, { name })}
      </Callout>
    ) : (
      <Callout tone="info" icon={<IconInfo size={16} />}>
        {intl.formatMessage(messages.usbUnknown)}
      </Callout>
    );

  const step1Title = intl.formatMessage(messages.step1Title);
  const step2Title = intl.formatMessage(messages.step2Title);
  const step3Title = intl.formatMessage(messages.step3Title);

  return (
    <div className="v2-enroll__adb">
      <p className="v2-enroll__note">{intl.formatMessage(messages.intro)}</p>

      {commands ? (
        <ol className="v2-enroll__adbsteps">
          <CommandStep
            index={1}
            title={step1Title}
            command={commands.install}
            extra={
              !noAgent ? (
                <a className="v2-enroll__adbdownload" href={apkUrl} download={DEFAULT_APK_FILENAME}>
                  {intl.formatMessage(messages.step1Download)}
                </a>
              ) : null
            }
            onCopied={() =>
              toast.push(
                'ok',
                intl.formatMessage(messages.copyStepToastTitle),
                intl.formatMessage(copyStepToastBody, { step: step1Title }),
              )
            }
          />
          <CommandStep
            index={2}
            title={step2Title}
            command={commands.setDeviceOwner}
            onCopied={() =>
              toast.push(
                'ok',
                intl.formatMessage(messages.copyStepToastTitle),
                intl.formatMessage(copyStepToastBody, { step: step2Title }),
              )
            }
          />
          <CommandStep
            index={3}
            title={step3Title}
            command={commands.broadcast}
            onCopied={() =>
              toast.push(
                'ok',
                intl.formatMessage(messages.copyStepToastTitle),
                intl.formatMessage(copyStepToastBody, { step: step3Title }),
              )
            }
          />
        </ol>
      ) : busy ? (
        <div role="status" className="v2-enroll__tokenwait">
          <Skeleton height="control" />
          <span className="v2-visually-hidden">{intl.formatMessage(messages.makingToken)}</span>
        </div>
      ) : (
        <span className="v2-enroll__tokenwait" role="status">
          {expired ? intl.formatMessage(messages.expired) : intl.formatMessage(messages.noToken)}
        </span>
      )}

      <div className="v2-enroll__adbactions">
        {commands ? (
          <Button
            key="copy-all"
            icon={copyAllState === 'copied' ? <IconCheck size={14} /> : <IconCopy size={14} />}
            onClick={() => void copyAll()}
          >
            {copyAllState === 'copied'
              ? intl.formatMessage(messages.copied)
              : intl.formatMessage(messages.copyAll)}
          </Button>
        ) : null}
        <Button
          key="new-token"
          icon={<IconSync size={14} />}
          onClick={onNewToken}
          pending={busy}
          pendingLabel={intl.formatMessage(messages.makingToken)}
        >
          {intl.formatMessage(messages.newToken)}
        </Button>
        <span className="v2-visually-hidden" aria-live="polite">
          {copyAllState === 'copied'
            ? intl.formatMessage(messages.copiedLive)
            : copyAllState === 'unavailable'
              ? intl.formatMessage(messages.copyAllUnavailableLive)
              : ''}
        </span>
      </div>

      <div className="v2-enroll__adbhint">
        <span className="v2-enroll__adbhinttitle">{intl.formatMessage(messages.expectedTitle)}</span>
        <p className="v2-enroll__note">
          <FormattedMessage
            id="enroll.adb.expected.hint"
            defaultMessage="Step 3 prints {enrolling} when the agent accepts the enrollment. A {dropped} with no {dataField} means Android dropped the broadcast (check that the app is installed, the package and full class name match, and {flag} is included). Other non-zero results report why it stopped ({notDeviceOwner}, missing or invalid arguments, {alreadyEnrolled}, or {busy})."
            values={{
              enrolling: <code className="v2-mono">result=-1, data="enrolling"</code>,
              dropped: <code className="v2-mono">result=0</code>,
              dataField: <code className="v2-mono">data=</code>,
              flag: <code className="v2-mono">--include-stopped-packages</code>,
              notDeviceOwner: <code className="v2-mono">not_device_owner</code>,
              alreadyEnrolled: <code className="v2-mono">already_enrolled</code>,
              busy: <code className="v2-mono">busy</code>,
            }}
          />
        </p>
      </div>

      {usbNotice}

      <KeyValueList variant="facts" items={facts} />
    </div>
  );
}
