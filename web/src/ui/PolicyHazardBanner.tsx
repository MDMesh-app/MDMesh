import { defineMessages, useIntl } from 'react-intl';
import type { PolicyHazard } from '../data/configFields';
import { Callout } from './Card';
import { IconWarning } from './icons';

const hazardMessages = defineMessages({
  adb: {
    id: 'ui.policyHazard.adb',
    defaultMessage:
      'Blocking USB debugging immediately ends active USB and wireless ADB sessions (including on emulators) and prevents ADB recovery over USB. Make sure another recovery path works before saving.',
  },
  usb: {
    id: 'ui.policyHazard.usb',
    defaultMessage:
      'Blocking USB data signaling cuts off wired file transfer, ADB, and USB peripherals until lifted from the console (charging continues).',
  },
  lockout: {
    id: 'ui.policyHazard.lockout',
    defaultMessage:
      'A misconfigured lockout policy can block local access to the device. Test on a spare device first.',
  },
  clock: {
    id: 'ui.policyHazard.clock',
    defaultMessage:
      'Locking date and time without working automatic time (NTP) can break HTTPS certificates and TLS connections if the device clock drifts.',
  },
});

export interface PolicyHazardBannerProps {
  hazard: PolicyHazard;
  className?: string;
}

/** Warning callout for high-impact policies (`adb`, `usb`, `lockout`, `clock`). */
export function PolicyHazardBanner({ hazard, className }: PolicyHazardBannerProps) {
  const intl = useIntl();
  return (
    <Callout tone="warn" icon={<IconWarning size={16} />} className={className}>
      {intl.formatMessage(hazardMessages[hazard])}
    </Callout>
  );
}
