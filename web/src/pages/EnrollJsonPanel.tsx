import type { ReactNode } from 'react';
import { defineMessages, FormattedMessage, useIntl } from 'react-intl';
import { adbEnrollCommands } from '../enroll/provisioning';
import {
  Button,
  IconCopy,
  IconDownload,
  IconSync,
  KeyValueList,
  NumberedSteps,
  Skeleton,
  useToast,
  type KeyValueItem,
} from '../ui';

/** The file name the agent looks for (agent FileProvisioning.FILE_NAME). */
const FILE_NAME = 'enroll.json';

export const jsonMessages = defineMessages({
  tab: { id: 'enroll.json.tab', defaultMessage: 'JSON (adb)', description: 'Enroll page method tab: enroll over adb with a file' },
  intro: {
    id: 'enroll.json.intro',
    defaultMessage:
      'For devices that can’t scan a QR code (no camera, no Google setup wizard): the same enrollment as a file, pushed to the device over adb.',
  },
  download: { id: 'enroll.json.download', defaultMessage: 'Download enroll.json' },
  copyFile: { id: 'enroll.json.copyFile', defaultMessage: 'Copy' },
  copyCommands: { id: 'enroll.json.copyCommands', defaultMessage: 'Copy commands' },
  newCode: { id: 'enroll.json.newCode', defaultMessage: 'New code' },
  making: { id: 'enroll.json.making', defaultMessage: 'Making a code…' },
  noCode: { id: 'enroll.json.noCode', defaultMessage: 'No code yet.' },
  expired: { id: 'enroll.json.expired', defaultMessage: 'This code has expired.' },
  copiedTitle: { id: 'enroll.json.copiedTitle', defaultMessage: 'Copied' },
  copiedFile: { id: 'enroll.json.copiedFile', defaultMessage: 'enroll.json copied to the clipboard.' },
  copiedCommands: { id: 'enroll.json.copiedCommands', defaultMessage: 'The adb commands are on the clipboard.' },
  copyFailedTitle: { id: 'enroll.json.copyFailedTitle', defaultMessage: 'Couldn’t copy' },
  copyFailed: { id: 'enroll.json.copyFailed', defaultMessage: 'Select the text and copy it yourself.' },
  wifiNote: {
    id: 'enroll.json.wifiNote',
    defaultMessage:
      'The Wi-Fi password is written into the file in plain text. The agent joins the network, then deletes the file.',
  },
  commandsAria: { id: 'enroll.json.commandsAria', defaultMessage: 'adb commands' },
  how: { id: 'enroll.json.how', defaultMessage: 'How to enroll over adb' },
});

/** The steps; JSX text with code in it, so each is a FormattedMessage (rich text tag: code). */
function steps(): ReactNode[] {
  const code = (chunks: ReactNode[]) => <code className="v2-mono">{chunks}</code>;
  return [
    <FormattedMessage
      key="reset"
      id="enroll.json.step.reset"
      defaultMessage="Remove all accounts or factory reset the device."
    />,
    <FormattedMessage key="adb" id="enroll.json.step.adb" defaultMessage="Turn on ADB and trust this PC." />,
    <FormattedMessage
      key="files"
      id="enroll.json.step.files"
      defaultMessage="Download <code>enroll.json</code> and put it next to <code>mdmesh-agent.apk</code>."
      values={{ code }}
    />,
    <FormattedMessage
      key="run"
      id="enroll.json.step.run"
      defaultMessage="Run the commands below in that folder to install and enroll the agent."
    />,
  ];
}

export interface EnrollJsonPanelProps {
  /** The file's text; null while there is no code. */
  json: string | null;
  busy: boolean;
  expired: boolean;
  /** The file carries a Wi-Fi password. */
  wifiPassword: boolean;
  facts: KeyValueItem[];
  onNewCode: () => void;
}

/** Enroll over adb: enroll.json to download or copy, and the commands that push it (agent FileProvisioning). */
export function EnrollJsonPanel({ json, busy, expired, wifiPassword, facts, onNewCode }: EnrollJsonPanelProps) {
  const intl = useIntl();
  const toast = useToast();
  const commands = adbEnrollCommands();
  // Copied with a final newline, so pasting them into a terminal runs the last one too.
  const ready = !!json && !expired;

  const copy = async (text: string, done: string) => {
    try {
      await navigator.clipboard.writeText(text);
      toast.push('ok', intl.formatMessage(jsonMessages.copiedTitle), done);
    } catch {
      toast.push('err', intl.formatMessage(jsonMessages.copyFailedTitle), intl.formatMessage(jsonMessages.copyFailed));
    }
  };

  const download = () => {
    if (!json) return;
    const url = URL.createObjectURL(new Blob([json], { type: 'application/json' }));
    const a = document.createElement('a');
    a.href = url;
    a.download = FILE_NAME;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 0);
  };

  let status: ReactNode = null;
  if (!ready) {
    status = busy ? (
      <div role="status" className="v2-enroll__tokenwait">
        <Skeleton height="control" />
        <span className="v2-visually-hidden">{intl.formatMessage(jsonMessages.making)}</span>
      </div>
    ) : (
      <span className="v2-enroll__tokenwait" role="status">
        {intl.formatMessage(expired ? jsonMessages.expired : jsonMessages.noCode)}
      </span>
    );
  }

  return (
    <div className="v2-enroll__json">
      <p className="v2-enroll__note">{intl.formatMessage(jsonMessages.intro)}</p>
      {status}
      <div className="v2-enroll__jsonactions">
        <Button variant="primary" icon={<IconDownload />} onClick={download} disabled={!ready}>
          {intl.formatMessage(jsonMessages.download)}
        </Button>
        <Button
          icon={<IconCopy />}
          onClick={() => json && copy(json, intl.formatMessage(jsonMessages.copiedFile))}
          disabled={!ready}
        >
          {intl.formatMessage(jsonMessages.copyFile)}
        </Button>
        <Button icon={<IconSync size={14} />} onClick={onNewCode} disabled={busy}>
          {intl.formatMessage(busy ? jsonMessages.making : jsonMessages.newCode)}
        </Button>
      </div>
      {ready && wifiPassword ? <p className="v2-enroll__note">{intl.formatMessage(jsonMessages.wifiNote)}</p> : null}
      <KeyValueList variant="facts" items={facts} />
      <details className="v2-enroll__how">
        <summary>{intl.formatMessage(jsonMessages.how)}</summary>
        <NumberedSteps steps={steps()} />
      </details>
      <pre className="v2-enroll__jsoncmds v2-mono" tabIndex={0} aria-label={intl.formatMessage(jsonMessages.commandsAria)}>
        {commands}
      </pre>
      <div>
        <Button size="sm" icon={<IconCopy />} onClick={() => copy(`${commands}\n`, intl.formatMessage(jsonMessages.copiedCommands))}>
          {intl.formatMessage(jsonMessages.copyCommands)}
        </Button>
      </div>
    </div>
  );
}
