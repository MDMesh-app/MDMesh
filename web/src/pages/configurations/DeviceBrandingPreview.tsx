import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import { cx } from '../../ui/cx';
import './DeviceBrandingPreview.css';

const messages = defineMessages<
  Record<
    | 'regionLabel'
    | 'statusTime'
    | 'statusSignal'
    | 'clockDate'
    | 'lockFallback'
    | 'managedFallback'
    | 'shortSupportFallback'
    | 'longSupportHeading'
    | 'longSupportFallback'
    | 'caption',
    NoMessageValues
  > & {
    managedBy: { organization: string };
  }
>({
  regionLabel: {
    id: 'configEditor.brandingPreview.regionLabel',
    defaultMessage: 'Live Android device branding preview',
  },
  statusTime: {
    id: 'configEditor.brandingPreview.statusTime',
    defaultMessage: '09:41',
  },
  statusSignal: {
    id: 'configEditor.brandingPreview.statusSignal',
    defaultMessage: '4G · 84%',
  },
  clockDate: {
    id: 'configEditor.brandingPreview.clockDate',
    defaultMessage: 'Tue, Dec 29',
  },
  lockFallback: {
    id: 'configEditor.brandingPreview.lockFallback',
    defaultMessage: 'No lock-screen text set',
  },
  managedBy: {
    id: 'configEditor.brandingPreview.managedBy',
    defaultMessage: 'Managed by {organization}',
  },
  managedFallback: {
    id: 'configEditor.brandingPreview.managedFallback',
    defaultMessage: 'Managed by your organization',
  },
  shortSupportFallback: {
    id: 'configEditor.brandingPreview.shortSupportFallback',
    defaultMessage: 'Default system blocked-action notice',
  },
  longSupportHeading: {
    id: 'configEditor.brandingPreview.longSupportHeading',
    defaultMessage: 'Device Admin details',
  },
  longSupportFallback: {
    id: 'configEditor.brandingPreview.longSupportFallback',
    defaultMessage: 'Default Device Admin details text',
  },
  caption: {
    id: 'configEditor.brandingPreview.caption',
    defaultMessage: 'Live device preview',
  },
});

export interface DeviceBrandingPreviewProps {
  organizationName?: string;
  lockScreenInfo?: string;
  shortSupportMessage?: string;
  longSupportMessage?: string;
  className?: string;
}

/**
 * Live Android lock-screen and "Managed by" disclosure preview rendered beside the
 * Identity → Device branding & lock screen inputs. Shows honest fallbacks when blank.
 */
export function DeviceBrandingPreview({
  organizationName,
  lockScreenInfo,
  shortSupportMessage,
  longSupportMessage,
  className,
}: DeviceBrandingPreviewProps) {
  const intl = useIntl();
  const org = (organizationName ?? '').trim();
  const lockText = (lockScreenInfo ?? '').trim();
  const shortSupport = (shortSupportMessage ?? '').trim();
  const longSupport = (longSupportMessage ?? '').trim();

  const statusTime = intl.formatMessage(messages.statusTime);

  return (
    <div className={cx('v2-brandprev', className)}>
      <aside className="v2-brandprev__frame" aria-label={intl.formatMessage(messages.regionLabel)}>
        <div className="v2-brandprev__status" aria-hidden="true">
          <span className="v2-num">{statusTime}</span>
          <span>{intl.formatMessage(messages.statusSignal)}</span>
        </div>

        <div className="v2-brandprev__clock" aria-hidden="true">
          <div className="v2-brandprev__time v2-num">{statusTime}</div>
          <div className="v2-brandprev__date">{intl.formatMessage(messages.clockDate)}</div>
        </div>

        <div className={cx('v2-brandprev__lock', !lockText && 'is-empty')}>
          {lockText || intl.formatMessage(messages.lockFallback)}
        </div>

        <div className="v2-brandprev__managed">
          <span className={cx('v2-brandprev__org', !org && 'is-empty')}>
            {org
              ? intl.formatMessage(messages.managedBy, { organization: org })
              : intl.formatMessage(messages.managedFallback)}
          </span>
          <span className={cx('v2-brandprev__support', !shortSupport && 'is-empty')}>
            {shortSupport || intl.formatMessage(messages.shortSupportFallback)}
          </span>
        </div>

        <div className="v2-brandprev__admin">
          <span className="v2-brandprev__admin-k">{intl.formatMessage(messages.longSupportHeading)}</span>
          <span className={cx('v2-brandprev__admin-v', !longSupport && 'is-empty')}>
            {longSupport || intl.formatMessage(messages.longSupportFallback)}
          </span>
        </div>
      </aside>
      <p className="v2-brandprev__caption">{intl.formatMessage(messages.caption)}</p>
    </div>
  );
}
