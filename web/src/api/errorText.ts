// What the console shows for a failed request. The server answers an error with a key (`error.permission.denied`);
// a caller that knows better words for its own keys looks those up first, and every caller falls back to
// apiErrorText, so a common key never reaches the screen as it is.
import { createIntl, createIntlCache, defineMessages, type IntlShape } from 'react-intl';
import { SOURCE_LOCALE, type Catalog } from '../i18n/locales';
import { REFUSED, UNREACHABLE, UNREADABLE } from './client';

const common = defineMessages({
  'error.internal.server': {
    id: 'api.error.internalServer',
    defaultMessage: 'The server couldn’t do this. Try again. If it keeps failing, the server log has the cause.',
  },
  'error.permission.denied': {
    id: 'api.error.permissionDenied',
    defaultMessage: 'You don’t have permission to do this.',
  },
  'error.notfound.object': {
    id: 'api.error.notFound',
    defaultMessage: 'The server no longer has this. It may have been deleted. Reload the page.',
  },
  'error.notfound.device': {
    id: 'api.error.deviceNotFound',
    defaultMessage: 'The server has no such device. It may have been deleted. Reload the page.',
  },
  // The agent endpoints' word for the same thing.
  'error.agent.device.unknown': {
    id: 'api.error.deviceNotFound',
    defaultMessage: 'The server has no such device. It may have been deleted. Reload the page.',
  },
  // Deleted meanwhile, or one the user's account may not use.
  'error.configuration.not.found': {
    id: 'api.error.configurationNotFound',
    defaultMessage:
      'The server has no such configuration, or your account can’t use it. It may have been deleted. Reload the page.',
  },
  // Optimistic-lock conflict: another save or app link change bumped the configuration's version first.
  'error.configuration.conflict': {
    id: 'api.error.configurationConflict',
    defaultMessage:
      'This configuration was changed elsewhere since you opened it. Reload to see the latest version before saving.',
  },
  'error.enrollment.default.codes': {
    id: 'api.error.defaultCodes',
    defaultMessage: 'Enrollment codes made with the server default still work. Clear it on Settings → Enrollment.',
  },
  'error.agent.command.invalid': {
    id: 'api.error.commandInvalid',
    defaultMessage: 'The command was incomplete, so it wasn’t queued. Reload the page and try again.',
  },
  'error.agent.command.notFound': {
    id: 'api.error.commandNotFound',
    defaultMessage: 'The server no longer has this command.',
  },
  'error.agent.command.notPending': {
    id: 'api.error.commandNotPending',
    defaultMessage: 'This command is no longer pending — it was already delivered or finished.',
  },
  'error.agent.sync.invalidMode': {
    id: 'api.error.syncInvalidMode',
    defaultMessage: 'The sync mode isn’t recognized. Reload the page and try again.',
  },
  'error.agent.sync.invalidTarget': {
    id: 'api.error.syncInvalidTarget',
    defaultMessage: 'Select devices or a configuration to sync, then try again.',
  },
  'error.agent.sync.tooMany': {
    id: 'api.error.syncTooMany',
    defaultMessage: 'You can sync at most 1,000 devices at once. Narrow the selection and try again.',
  },
  'error.application.name.empty': {
    id: 'api.error.applicationNameEmpty',
    defaultMessage: 'Enter an application name.',
  },
  'error.application.name.tooLong': {
    id: 'api.error.applicationNameTooLong',
    defaultMessage: 'Application name must be 500 characters or fewer.',
  },
  'error.application.pkg.invalid': {
    id: 'api.error.applicationPkgInvalid',
    defaultMessage: 'Enter a valid Android package name (for example, com.example.app).',
  },
  'error.application.url.invalid': {
    id: 'api.error.applicationUrlInvalid',
    defaultMessage: 'Enter a valid http:// or https:// URL.',
  },
  'error.application.version.empty': {
    id: 'api.error.applicationVersionEmpty',
    defaultMessage: 'Enter an application version.',
  },
  'error.application.version.invalid': {
    id: 'api.error.applicationVersionInvalid',
    defaultMessage: 'Application version contains invalid characters.',
  },
  'error.application.version.tooLong': {
    id: 'api.error.applicationVersionTooLong',
    defaultMessage: 'Version name must be 50 characters or fewer.',
  },
  'error.application.not.found': {
    id: 'api.error.applicationNotFound',
    defaultMessage: 'That application no longer exists.',
  },
  'error.application.version.not.found': {
    id: 'api.error.applicationVersionNotFound',
    defaultMessage: 'That application version no longer exists.',
  },
  'error.application.version.last': {
    id: 'api.error.applicationVersionLast',
    defaultMessage: 'This is the only version of the application. Delete the application instead.',
  },
  'error.application.config.reference.exists': {
    id: 'api.error.applicationConfigReferenceExists',
    defaultMessage: 'This application version is still used by one or more configurations.',
  },
  'error.application.sha256.invalid': {
    id: 'api.error.applicationSha256Invalid',
    defaultMessage: 'SHA-256 must be 64 hexadecimal characters.',
  },
  'error.duplicate.application': {
    id: 'api.error.duplicateApplication',
    defaultMessage: 'An application with this package name already exists.',
  },
  'error.configuration.name.empty': {
    id: 'api.error.configurationNameEmpty',
    defaultMessage: 'Enter a configuration name.',
  },
  'error.configuration.name.tooLong': {
    id: 'api.error.configurationNameTooLong',
    defaultMessage: 'Configuration name must be 100 characters or fewer.',
  },
  'error.configuration.qr.invalid': {
    id: 'api.error.configurationQrInvalid',
    defaultMessage: 'Extra QR parameters must be a valid JSON object.',
  },
  'error.configuration.wifi.security.invalid': {
    id: 'api.error.configurationWifiSecurityInvalid',
    defaultMessage: 'Choose a supported Wi-Fi security type (NONE, WPA, WEP, or EAP).',
  },
  'error.configuration.updateTime.invalid': {
    id: 'api.error.configurationUpdateTimeInvalid',
    defaultMessage: 'Enter a valid time in HH:MM format.',
  },
  'error.policies.tooLarge': {
    id: 'api.error.policiesTooLarge',
    defaultMessage: 'Configuration policies exceed the 32 KB limit.',
  },
  'error.policies.legacyKey': {
    id: 'api.error.policiesLegacyKey',
    defaultMessage: 'That policy uses a dedicated configuration field and cannot be set under policies.',
  },
  'error.policies.unknownKey': {
    id: 'api.error.policiesUnknownKey',
    defaultMessage: 'Configuration policies contain an unrecognized policy key.',
  },
  'error.policies.invalidValue': {
    id: 'api.error.policiesInvalidValue',
    defaultMessage: 'Configuration policies contain an invalid policy value.',
  },
  'error.policies.systemUpdate.invalid': {
    id: 'api.error.policiesSystemUpdateInvalid',
    defaultMessage: 'OS update policy is not valid.',
  },
  'error.policies.systemUpdate.policy.invalid': {
    id: 'api.error.policiesSystemUpdatePolicyInvalid',
    defaultMessage: 'Choose Automatic, Windowed, or Postpone for the OS update policy.',
  },
  'error.policies.systemUpdate.window.required': {
    id: 'api.error.policiesSystemUpdateWindowRequired',
    defaultMessage: 'Windowed OS updates require both a start time and an end time.',
  },
  'error.policies.systemUpdate.window.forbidden': {
    id: 'api.error.policiesSystemUpdateWindowForbidden',
    defaultMessage: 'Install window times can only be set when the OS update policy is Windowed.',
  },
  'error.policies.systemUpdate.window.invalid': {
    id: 'api.error.policiesSystemUpdateWindowInvalid',
    defaultMessage: 'OS update window start and end times must be different valid times of day.',
  },
  'error.policies.systemUpdate.freezePeriods.tooMany': {
    id: 'api.error.policiesSystemUpdateFreezeTooMany',
    defaultMessage: 'You can define at most 10 OS update freeze periods.',
  },
  'error.policies.systemUpdate.freezePeriods.invalid': {
    id: 'api.error.policiesSystemUpdateFreezeInvalid',
    defaultMessage: 'Each freeze period needs valid start and end dates in MM-DD format.',
  },
  'error.policies.systemUpdate.freezePeriods.tooLong': {
    id: 'api.error.policiesSystemUpdateFreezeTooLong',
    defaultMessage: 'Each OS update freeze period can be at most 90 days long.',
  },
  'error.policies.systemUpdate.freezePeriods.tooClose': {
    id: 'api.error.policiesSystemUpdateFreezeTooClose',
    defaultMessage: 'OS update freeze periods must be separated by at least 60 days.',
  },
  'error.policies.organization.invalid': {
    id: 'api.error.policiesOrganizationInvalid',
    defaultMessage: 'Organization policy is not valid.',
  },
  'error.policies.organization.unknownKey': {
    id: 'api.error.policiesOrganizationUnknownKey',
    defaultMessage: 'Organization policy contains an unrecognized field.',
  },
  'error.policies.organization.name.invalid': {
    id: 'api.error.policiesOrganizationNameInvalid',
    defaultMessage: 'Organization name must be single-line text without control characters.',
  },
  'error.policies.organization.name.tooLong': {
    id: 'api.error.policiesOrganizationNameTooLong',
    defaultMessage: 'Organization name must be 128 characters or fewer.',
  },
  'error.policies.organization.lockScreenInfo.invalid': {
    id: 'api.error.policiesOrganizationLockScreenInfoInvalid',
    defaultMessage: 'Lock-screen text contains invalid control characters.',
  },
  'error.policies.organization.lockScreenInfo.tooLong': {
    id: 'api.error.policiesOrganizationLockScreenInfoTooLong',
    defaultMessage: 'Lock-screen text must be 256 characters or fewer.',
  },
  'error.policies.organization.shortSupportMessage.invalid': {
    id: 'api.error.policiesOrganizationShortSupportInvalid',
    defaultMessage: 'Short support message contains invalid control characters.',
  },
  'error.policies.organization.shortSupportMessage.tooLong': {
    id: 'api.error.policiesOrganizationShortSupportTooLong',
    defaultMessage: 'Short support message must be 200 characters or fewer.',
  },
  'error.policies.organization.longSupportMessage.invalid': {
    id: 'api.error.policiesOrganizationLongSupportInvalid',
    defaultMessage: 'Long support message contains invalid control characters.',
  },
  'error.policies.organization.longSupportMessage.tooLong': {
    id: 'api.error.policiesOrganizationLongSupportTooLong',
    defaultMessage: 'Long support message must be 1,000 characters or fewer.',
  },
  'error.policies.kioskTitle.invalid': {
    id: 'api.error.policiesKioskTitleInvalid',
    defaultMessage: 'Kiosk title must be single-line text without control characters.',
  },
  'error.policies.kioskTitle.tooLong': {
    id: 'api.error.policiesKioskTitleTooLong',
    defaultMessage: 'Kiosk title must be 80 characters or fewer.',
  },
  'error.policies.system.invalid': {
    id: 'api.error.policiesSystemInvalid',
    defaultMessage: 'System and display settings are not valid.',
  },
  'error.policies.system.screenTimeout.invalid': {
    id: 'api.error.policiesSystemScreenTimeoutInvalid',
    defaultMessage: 'Screen timeout must be between 15 and 3,600 seconds.',
  },
  'error.policies.system.timeZone.invalid': {
    id: 'api.error.policiesSystemTimeZoneInvalid',
    defaultMessage: 'Enter a valid IANA time zone (for example, UTC or America/New_York).',
  },
  'error.policies.system.autoTime.invalid': {
    id: 'api.error.policiesSystemAutoTimeInvalid',
    defaultMessage: 'Automatic time must be on or off.',
  },
  'error.policies.system.autoBrightness.invalid': {
    id: 'api.error.policiesSystemAutoBrightnessInvalid',
    defaultMessage: 'Adaptive brightness must be on or off.',
  },
  'error.policies.system.brightness.invalid': {
    id: 'api.error.policiesSystemBrightnessInvalid',
    defaultMessage: 'Screen brightness must be between 0% and 100%.',
  },
  'error.policies.system.keepScreenOn.invalid': {
    id: 'api.error.policiesSystemKeepScreenOnInvalid',
    defaultMessage: 'Keep screen on while plugged in must be on or off.',
  },
  'error.policies.passwordPolicy.invalid': {
    id: 'api.error.policiesPasswordPolicyInvalid',
    defaultMessage: 'Password policy is not valid.',
  },
  'error.policies.passwordPolicy.complexity.invalid': {
    id: 'api.error.policiesPasswordPolicyComplexityInvalid',
    defaultMessage: 'Choose None, Low, Medium, or High for required passcode complexity.',
  },
  'error.policies.passwordPolicy.maxTimeToLockSec.invalid': {
    id: 'api.error.policiesPasswordPolicyMaxTimeToLockInvalid',
    defaultMessage: 'Auto-lock timeout must be 0 (no limit) or between 15 and 86,400 seconds.',
  },
  'error.policies.passwordPolicy.conflictWithKeyguard': {
    id: 'api.error.policiesPasswordPolicyConflictWithKeyguard',
    defaultMessage: 'Passcode complexity cannot be required while the device lock screen is blocked.',
  },
  'error.policies.privateDns.invalid': {
    id: 'api.error.policiesPrivateDnsInvalid',
    defaultMessage: 'Private DNS policy is not valid.',
  },
  'error.policies.privateDns.mode.invalid': {
    id: 'api.error.policiesPrivateDnsModeInvalid',
    defaultMessage: 'Choose Automatic or Custom hostname for Private DNS.',
  },
  'error.policies.privateDns.host.required': {
    id: 'api.error.policiesPrivateDnsHostRequired',
    defaultMessage: 'Enter a DNS-over-TLS hostname when Private DNS uses a custom hostname.',
  },
  'error.policies.privateDns.host.forbidden': {
    id: 'api.error.policiesPrivateDnsHostForbidden',
    defaultMessage: 'A Private DNS hostname can only be set when Private DNS uses a custom hostname.',
  },
  'error.policies.privateDns.host.invalid': {
    id: 'api.error.policiesPrivateDnsHostInvalid',
    defaultMessage: 'Enter a valid DNS hostname (for example, dns.quad9.net), without a scheme, port, or IP address.',
  },
  'error.policies.privateDns.lock.invalid': {
    id: 'api.error.policiesPrivateDnsLockInvalid',
    defaultMessage: 'Private DNS lock must be true or false.',
  },
  'error.policies.checkInSchedule.invalid': {
    id: 'api.error.policiesCheckInScheduleInvalid',
    defaultMessage: 'Connectivity schedule is not valid.',
  },
  'error.policies.checkInSchedule.window.required': {
    id: 'api.error.policiesCheckInScheduleWindowRequired',
    defaultMessage: 'Connectivity schedule requires an active time window.',
  },
  'error.policies.checkInSchedule.window.invalid': {
    id: 'api.error.policiesCheckInScheduleWindowInvalid',
    defaultMessage: 'Choose valid opening and closing times and at least one day of the week.',
  },
  'error.policies.checkInSchedule.days.required': {
    id: 'api.error.policiesCheckInScheduleDaysRequired',
    defaultMessage: 'Select at least one day of the week for the connectivity schedule.',
  },
  'error.policies.checkInSchedule.duration.invalid': {
    id: 'api.error.policiesCheckInScheduleDurationInvalid',
    defaultMessage: 'The active window must be at least 1 hour open and at least 1 hour closed.',
  },
  'error.rollout.version.empty': {
    id: 'api.error.rolloutVersionEmpty',
    defaultMessage: 'Enter a target version.',
  },
  'error.rollout.version.tooLong': {
    id: 'api.error.rolloutVersionTooLong',
    defaultMessage: 'Target version must be 64 characters or fewer.',
  },
  'error.rollout.package.invalid': {
    id: 'api.error.rolloutPackageInvalid',
    defaultMessage: 'Enter a valid Android package name.',
  },
  'error.rollout.versionCode.invalid': {
    id: 'api.error.rolloutVersionCodeInvalid',
    defaultMessage: 'Version code must be a positive integer.',
  },
  'error.user.login.tooLong': {
    id: 'api.error.userLoginTooLong',
    defaultMessage: 'Username must be 30 characters or fewer.',
  },
  'error.user.name.tooLong': {
    id: 'api.error.userNameTooLong',
    defaultMessage: 'Name must be 50 characters or fewer.',
  },
  'error.user.email.invalid': {
    id: 'api.error.userEmailInvalid',
    defaultMessage: 'Enter a valid email address.',
  },
  'error.group.name.empty': {
    id: 'api.error.groupNameEmpty',
    defaultMessage: 'Enter a group name.',
  },
  'error.group.name.tooLong': {
    id: 'api.error.groupNameTooLong',
    defaultMessage: 'Group name must be 100 characters or fewer.',
  },
  'error.icon.name.empty': {
    id: 'api.error.iconNameEmpty',
    defaultMessage: 'Enter an icon name.',
  },
  'error.icon.name.tooLong': {
    id: 'api.error.iconNameTooLong',
    defaultMessage: 'Icon name must be 64 characters or fewer.',
  },
  'error.file.apk.invalid': {
    id: 'api.error.fileApkInvalid',
    defaultMessage: 'That file is not a valid Android APK.',
  },
  'error.file.url.empty': {
    id: 'api.error.fileUrlEmpty',
    defaultMessage: 'Enter a valid file URL.',
  },
  'error.device.limit.exceeded': {
    id: 'api.error.deviceLimitExceeded',
    defaultMessage: 'Device limit reached for this account.',
  },
  'error.auth.invalid': {
    id: 'api.error.authInvalid',
    defaultMessage: 'Wrong username or password.',
  },
  'error.password.reset.unavailable': {
    id: 'api.error.passwordResetUnavailable',
    defaultMessage: 'Password recovery is not configured on this server.',
  },
  'error.params.invalid': {
    id: 'api.error.paramsInvalid',
    defaultMessage: 'The request parameters are not valid.',
  },
  'error.user.remove.self': {
    id: 'api.error.userRemoveSelf',
    defaultMessage: 'You can’t delete your own account.',
  },
  'error.user.not.found': {
    id: 'api.error.userNotFound',
    defaultMessage: 'This account no longer exists. Reload the page.',
  },
  // The client's own reasons (api/client.ts).
  [UNREACHABLE]: { id: 'api.error.unreachable', defaultMessage: 'The server can’t be reached.' },
  [REFUSED]: { id: 'api.error.refused', defaultMessage: 'The server turned the request down.' },
  [UNREADABLE]: { id: 'api.error.unreadable', defaultMessage: 'The server’s answer couldn’t be read.' },
  // A server key this console has no words for.
  unknownKey: { id: 'api.error.unknownKey', defaultMessage: 'The server couldn’t do this.' },
});

/** A server error key ("error.configuration.not.found"), not a sentence. */
const SERVER_KEY = /^error(\.[\w-]+)+$/;

const cache = createIntlCache();
let intl: IntlShape = createIntl({ locale: SOURCE_LOCALE, defaultLocale: SOURCE_LOCALE }, cache);

/** Called by IntlRoot when the console's locale is set, so this text is in the console's language. */
export function setErrorTextLocale(locale: string, messages?: Catalog): void {
  intl = createIntl({ locale, defaultLocale: SOURCE_LOCALE, messages }, cache);
}

/**
 * `text` as a sentence, for splicing an error, which may or may not be a sentence, into longer text. Text that ends in
 * . ! ? or …, also inside a closing quote or bracket, is left as it is. A trailing ; : or , becomes a full stop, any
 * other end gets one, and no text stays no text.
 */
export function asSentence(text: string): string {
  const t = text.trim().replace(/\s*[;:,]+$/, '');
  if (!t) return '';
  return /[.!?…]["'”’»)\]]*$/.test(t) ? t : `${t}.`;
}

/**
 * A failed request's message in words: a common key's sentence, a key this console doesn't know as a plain sentence,
 * the server's own sentence as it is; '' for anything not an Error. Callers that know their own keys look them up first.
 */
export function apiErrorText(e: unknown): string {
  const message = e instanceof Error ? e.message : '';
  if (Object.prototype.hasOwnProperty.call(common, message)) return intl.formatMessage(common[message as keyof typeof common]);
  return SERVER_KEY.test(message) ? intl.formatMessage(common.unknownKey) : message;
}
