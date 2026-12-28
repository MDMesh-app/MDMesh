import { afterEach, describe, expect, it } from 'vitest';
import { bundleErrorText } from './applications';
import { ApiError } from './client';
import { commandErrorText } from './commands';
import { bulkErrorText } from './devices';
import { apiErrorText, asSentence, setErrorTextLocale } from './errorText';
import { managementError } from './users';

const refused = (key: string) => new ApiError(key, 'ERROR', 200);

describe('asSentence', () => {
  it('adds a full stop only where one is missing', () => {
    expect(asSentence('Session expired')).toBe('Session expired.');
    expect(asSentence('You don’t have permission to do this. ')).toBe('You don’t have permission to do this.');
    expect(asSentence('Try again?')).toBe('Try again?');
  });

  it('counts any closing punctuation as the end, even inside a quote or bracket', () => {
    expect(asSentence('Wait!')).toBe('Wait!');
    expect(asSentence('Still working…')).toBe('Still working…');
    expect(asSentence('Still working...')).toBe('Still working...');
    expect(asSentence('The server said “No.”')).toBe('The server said “No.”');
    expect(asSentence('The server said "No."')).toBe('The server said "No."');
    expect(asSentence("It said 'done!'")).toBe("It said 'done!'");
    expect(asSentence('Try again (it may work.)')).toBe('Try again (it may work.)');
    expect(asSentence('Wrong value [42?]')).toBe('Wrong value [42?]');
    expect(asSentence('The server said “No”')).toBe('The server said “No”.');
    expect(asSentence('Request failed (HTTP 502)')).toBe('Request failed (HTTP 502).');
  });

  it('ends a sentence that trails off in ; : or , with a full stop instead', () => {
    expect(asSentence('Bad request;')).toBe('Bad request.');
    expect(asSentence('Bad request: ')).toBe('Bad request.');
    expect(asSentence('Bad request,')).toBe('Bad request.');
  });

  it('leaves no text as no text', () => {
    expect(asSentence('')).toBe('');
    expect(asSentence('   ')).toBe('');
    expect(asSentence(':')).toBe('');
  });
});

describe('apiErrorText', () => {
  afterEach(() => setErrorTextLocale('en'));

  it('says what the common server keys mean, in words', () => {
    expect(apiErrorText(refused('error.internal.server'))).toBe(
      'The server couldn’t do this. Try again. If it keeps failing, the server log has the cause.',
    );
    expect(apiErrorText(refused('error.permission.denied'))).toBe('You don’t have permission to do this.');
    expect(apiErrorText(refused('error.notfound.object'))).toBe(
      'The server no longer has this. It may have been deleted. Reload the page.',
    );
    expect(apiErrorText(refused('error.notfound.device'))).toBe(
      'The server has no such device. It may have been deleted. Reload the page.',
    );
    expect(apiErrorText(refused('error.agent.device.unknown'))).toBe(
      'The server has no such device. It may have been deleted. Reload the page.',
    );
    expect(apiErrorText(refused('error.configuration.not.found'))).toBe(
      'The server has no such configuration, or your account can’t use it. It may have been deleted. Reload the page.',
    );
    expect(apiErrorText(refused('error.agent.command.invalid'))).toBe(
      'The command was incomplete, so it wasn’t queued. Reload the page and try again.',
    );
    expect(apiErrorText(refused('error.application.version.last'))).toBe(
      'This is the only version of the application. Delete the application instead.',
    );
    expect(apiErrorText(refused('error.application.config.reference.exists'))).toBe(
      'This application version is still used by one or more configurations.',
    );
    expect(apiErrorText(refused('error.file.apk.invalid'))).toBe('That file is not a valid Android APK.');
    expect(apiErrorText(refused('error.device.limit.exceeded'))).toBe('Device limit reached for this account.');
    expect(apiErrorText(refused('error.application.url.invalid'))).toBe('Enter a valid http:// or https:// URL.');
    expect(apiErrorText(refused('error.application.pkg.invalid'))).toBe(
      'Enter a valid Android package name (for example, com.example.app).',
    );
    expect(apiErrorText(refused('error.configuration.qr.invalid'))).toBe(
      'Extra QR parameters must be a valid JSON object.',
    );
    expect(apiErrorText(refused('error.policies.tooLarge'))).toBe(
      'Configuration policies exceed the 32 KB limit.',
    );
    expect(apiErrorText(refused('error.policies.legacyKey'))).toBe(
      'That policy uses a dedicated configuration field and cannot be set under policies.',
    );
    expect(apiErrorText(refused('error.policies.unknownKey'))).toBe(
      'Configuration policies contain an unrecognized policy key.',
    );
    expect(apiErrorText(refused('error.policies.invalidValue'))).toBe(
      'Configuration policies contain an invalid policy value.',
    );
    expect(apiErrorText(refused('error.policies.systemUpdate.invalid'))).toBe('OS update policy is not valid.');
    expect(apiErrorText(refused('error.policies.systemUpdate.policy.invalid'))).toBe(
      'Choose Automatic, Windowed, or Postpone for the OS update policy.',
    );
    expect(apiErrorText(refused('error.policies.systemUpdate.window.required'))).toBe(
      'Windowed OS updates require both a start time and an end time.',
    );
    expect(apiErrorText(refused('error.policies.systemUpdate.window.forbidden'))).toBe(
      'Install window times can only be set when the OS update policy is Windowed.',
    );
    expect(apiErrorText(refused('error.policies.systemUpdate.window.invalid'))).toBe(
      'OS update window start and end times must be different valid times of day.',
    );
    expect(apiErrorText(refused('error.policies.systemUpdate.freezePeriods.tooMany'))).toBe(
      'You can define at most 10 OS update freeze periods.',
    );
    expect(apiErrorText(refused('error.policies.systemUpdate.freezePeriods.invalid'))).toBe(
      'Each freeze period needs valid start and end dates in MM-DD format.',
    );
    expect(apiErrorText(refused('error.policies.systemUpdate.freezePeriods.tooLong'))).toBe(
      'Each OS update freeze period can be at most 90 days long.',
    );
    expect(apiErrorText(refused('error.policies.systemUpdate.freezePeriods.tooClose'))).toBe(
      'OS update freeze periods must be separated by at least 60 days.',
    );
    expect(apiErrorText(refused('error.policies.organization.invalid'))).toBe('Organization policy is not valid.');
    expect(apiErrorText(refused('error.policies.organization.unknownKey'))).toBe(
      'Organization policy contains an unrecognized field.',
    );
    expect(apiErrorText(refused('error.policies.organization.name.invalid'))).toBe(
      'Organization name must be single-line text without control characters.',
    );
    expect(apiErrorText(refused('error.policies.organization.name.tooLong'))).toBe(
      'Organization name must be 128 characters or fewer.',
    );
    expect(apiErrorText(refused('error.policies.organization.lockScreenInfo.invalid'))).toBe(
      'Lock-screen text contains invalid control characters.',
    );
    expect(apiErrorText(refused('error.policies.organization.lockScreenInfo.tooLong'))).toBe(
      'Lock-screen text must be 256 characters or fewer.',
    );
    expect(apiErrorText(refused('error.policies.organization.shortSupportMessage.invalid'))).toBe(
      'Short support message contains invalid control characters.',
    );
    expect(apiErrorText(refused('error.policies.organization.shortSupportMessage.tooLong'))).toBe(
      'Short support message must be 200 characters or fewer.',
    );
    expect(apiErrorText(refused('error.policies.organization.longSupportMessage.invalid'))).toBe(
      'Long support message contains invalid control characters.',
    );
    expect(apiErrorText(refused('error.policies.organization.longSupportMessage.tooLong'))).toBe(
      'Long support message must be 1,000 characters or fewer.',
    );
    expect(apiErrorText(refused('error.policies.kioskTitle.invalid'))).toBe(
      'Kiosk title must be single-line text without control characters.',
    );
    expect(apiErrorText(refused('error.policies.kioskTitle.tooLong'))).toBe(
      'Kiosk title must be 80 characters or fewer.',
    );
    expect(apiErrorText(refused('error.policies.system.invalid'))).toBe('System and display settings are not valid.');
    expect(apiErrorText(refused('error.policies.system.screenTimeout.invalid'))).toBe(
      'Screen timeout must be between 15 and 3,600 seconds.',
    );
    expect(apiErrorText(refused('error.policies.system.timeZone.invalid'))).toBe(
      'Enter a valid IANA time zone (for example, UTC or America/New_York).',
    );
    expect(apiErrorText(refused('error.policies.system.autoTime.invalid'))).toBe(
      'Automatic time must be on or off.',
    );
    expect(apiErrorText(refused('error.policies.system.autoBrightness.invalid'))).toBe(
      'Adaptive brightness must be on or off.',
    );
    expect(apiErrorText(refused('error.policies.system.brightness.invalid'))).toBe(
      'Screen brightness must be between 0% and 100%.',
    );
    expect(apiErrorText(refused('error.policies.system.keepScreenOn.invalid'))).toBe(
      'Keep screen on while plugged in must be on or off.',
    );
    expect(apiErrorText(refused('error.policies.passwordPolicy.invalid'))).toBe('Password policy is not valid.');
    expect(apiErrorText(refused('error.policies.passwordPolicy.complexity.invalid'))).toBe(
      'Choose None, Low, Medium, or High for required passcode complexity.',
    );
    expect(apiErrorText(refused('error.policies.passwordPolicy.maxTimeToLockSec.invalid'))).toBe(
      'Auto-lock timeout must be 0 (no limit) or between 15 and 86,400 seconds.',
    );
    expect(apiErrorText(refused('error.policies.passwordPolicy.conflictWithKeyguard'))).toBe(
      'Passcode complexity cannot be required while the device lock screen is blocked.',
    );
    expect(apiErrorText(refused('error.policies.privateDns.invalid'))).toBe('Private DNS policy is not valid.');
    expect(apiErrorText(refused('error.policies.privateDns.mode.invalid'))).toBe(
      'Choose Automatic or Custom hostname for Private DNS.',
    );
    expect(apiErrorText(refused('error.policies.privateDns.host.required'))).toBe(
      'Enter a DNS-over-TLS hostname when Private DNS uses a custom hostname.',
    );
    expect(apiErrorText(refused('error.policies.privateDns.host.forbidden'))).toBe(
      'A Private DNS hostname can only be set when Private DNS uses a custom hostname.',
    );
    expect(apiErrorText(refused('error.policies.privateDns.host.invalid'))).toBe(
      'Enter a valid DNS hostname (for example, dns.quad9.net), without a scheme, port, or IP address.',
    );
    expect(apiErrorText(refused('error.policies.privateDns.lock.invalid'))).toBe(
      'Private DNS lock must be true or false.',
    );
    expect(apiErrorText(refused('error.rollout.versionCode.invalid'))).toBe(
      'Version code must be a positive integer.',
    );
    expect(apiErrorText(refused('error.user.login.tooLong'))).toBe('Username must be 30 characters or fewer.');
    expect(apiErrorText(refused('error.user.email.invalid'))).toBe('Enter a valid email address.');
    expect(apiErrorText(refused('error.group.name.empty'))).toBe('Enter a group name.');
    expect(apiErrorText(refused('error.icon.name.empty'))).toBe('Enter an icon name.');
    expect(managementError(refused('error.user.remove.self'))).toBe('You can’t delete your own account.');
    expect(managementError(refused("Can't remove self"))).toBe('You can’t delete your own account.');
  });

  it('shows anything else as it is, and nothing for what isn’t an error', () => {
    expect(apiErrorText(refused('name must be at most 100 characters'))).toBe('name must be at most 100 characters');
    expect(apiErrorText(refused('toString'))).toBe('toString');
    expect(apiErrorText('error.internal.server')).toBe('');
  });

  it('says a key it has no words for as a plain sentence, never the key', () => {
    expect(apiErrorText(refused('error.something.new'))).toBe('The server couldn’t do this.');
    expect(apiErrorText(refused('error.agent.token-maxUses'))).toBe('The server couldn’t do this.');
    // A sentence that happens to start with "error" stays as it is.
    expect(apiErrorText(refused('error in line 3'))).toBe('error in line 3');
  });

  it('speaks the console’s language once IntlRoot sets it', () => {
    setErrorTextLocale('xx', { 'api.error.permissionDenied': 'Nicht erlaubt.' });
    expect(apiErrorText(refused('error.permission.denied'))).toBe('Nicht erlaubt.');
  });

  it('is where every error helper ends, after its own words', () => {
    const internal = 'The server couldn’t do this. Try again. If it keeps failing, the server log has the cause.';
    expect(managementError(refused('error.internal.server'))).toBe(internal);
    expect(bulkErrorText(refused('error.internal.server'))).toBe(internal);
    expect(bundleErrorText(refused('error.internal.server'))).toBe(internal);
    expect(commandErrorText(refused('error.permission.denied'))).toBe('You don’t have permission to do this.');
    expect(commandErrorText(refused('error.agent.command.invalid'))).toBe(
      'The command was incomplete, so it wasn’t queued. Reload the page and try again.',
    );
    // A helper's own words for a key still come first.
    expect(managementError(refused('error.permission.denied'))).toBe(
      'Not allowed. You can give only the access you have, and change only accounts within your own access.',
    );
    expect(commandErrorText(refused('error.agent.command.wiped'))).toBe('The device was wiped, so it takes no more commands.');
  });
});
