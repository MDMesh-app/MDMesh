import { execFileSync } from 'node:child_process';
import { describe, expect, it } from 'vitest';
import {
  ADB_ENROLL_ACTION,
  ADB_ENROLL_RECEIVER_CLASS,
  ADMIN_RECEIVER_CLASS,
  DEBUG_AGENT_PACKAGE,
  EXTRA_ENROLL_TOKEN,
  EXTRA_SERVER_URL,
  RELEASE_AGENT_PACKAGE,
  adbShellQuote,
  buildAdbCommands,
  fullComponentName,
  readUsbDebuggingState,
} from './adbCommands';

describe('buildAdbCommands', () => {
  it('emits full component class names for release builds and never shorthand /.Class', () => {
    const cmds = buildAdbCommands({
      agentPackage: RELEASE_AGENT_PACKAGE,
      serverUrl: 'https://mdm.example.com',
      token: '5f0c9a2e-7b41-4d8e-9c3a-000000000001',
    });

    expect(cmds.install).toBe('adb install -r mdmesh-agent.apk');
    expect(cmds.setDeviceOwner).toBe(
      `adb shell dpm set-device-owner ${RELEASE_AGENT_PACKAGE}/${ADMIN_RECEIVER_CLASS}`,
    );
    expect(cmds.broadcast).toBe(
      `adb shell am broadcast --include-stopped-packages -a ${ADB_ENROLL_ACTION} -n ${RELEASE_AGENT_PACKAGE}/${ADB_ENROLL_RECEIVER_CLASS} --es ${EXTRA_SERVER_URL} 'https://mdm.example.com' --es ${EXTRA_ENROLL_TOKEN} '5f0c9a2e-7b41-4d8e-9c3a-000000000001'`,
    );
    expect(cmds.setDeviceOwner).not.toContain('/.');
    expect(cmds.broadcast).not.toContain('/.');
    expect(cmds.all).toBe([cmds.install, cmds.setDeviceOwner, cmds.broadcast].join('\n'));
  });

  it('emits full component class names for debug builds (.debug applicationIdSuffix)', () => {
    const cmds = buildAdbCommands({
      agentPackage: DEBUG_AGENT_PACKAGE,
      serverUrl: 'https://dev.example.com:8443',
      token: 'debug-tok-123',
    });

    expect(cmds.setDeviceOwner).toBe(
      `adb shell dpm set-device-owner ${DEBUG_AGENT_PACKAGE}/com.mdmesh.agent.admin.AdminReceiver`,
    );
    expect(cmds.broadcast).toContain('--include-stopped-packages');
    expect(cmds.broadcast).toContain(`-a com.mdmesh.agent.action.ADB_ENROLL`);
    expect(cmds.broadcast).toContain(
      `-n ${DEBUG_AGENT_PACKAGE}/com.mdmesh.agent.provisioning.AdbEnrollReceiver`,
    );
    expect(cmds.broadcast).toContain(`--es com.mdmesh.SERVER_URL 'https://dev.example.com:8443'`);
    expect(cmds.broadcast).toContain(`--es com.mdmesh.ENROLL_TOKEN 'debug-tok-123'`);
    expect(cmds.setDeviceOwner).not.toContain('/.');
    expect(cmds.broadcast).not.toContain('/.');
  });

  it('quotes custom APK paths with spaces safely for the host shell', () => {
    const cmds = buildAdbCommands({
      agentPackage: RELEASE_AGENT_PACKAGE,
      serverUrl: 'https://mdm.example.com',
      token: 'tok',
      apkFile: '/tmp/my builds/mdmesh agent.apk',
    });
    expect(cmds.install).toBe("adb install -r '/tmp/my builds/mdmesh agent.apk'");
  });

  it('falls back to the debug package if agentPackage is blank', () => {
    expect(fullComponentName('   ', ADMIN_RECEIVER_CLASS)).toBe(
      `${DEBUG_AGENT_PACKAGE}/${ADMIN_RECEIVER_CLASS}`,
    );
  });
});

describe('adbShellQuote', () => {
  const cases = [
    'https://mdm.example.com',
    'https://mdm.example.com:8443/sub/path',
    'https://mdm.example.com/?a=1&b=2',
    'tok with spaces',
    "tok'with'quotes",
    'tok"double"quotes',
    'tok$HOME`id`;rm -rf /',
    'a\\b\\c!d(e)[f]{g}*?~#|<>',
    '',
  ];

  it.each(cases)('round-trips %j safely through both host sh and Android device sh', (raw) => {
    const quoted = adbShellQuote(raw);
    // Layer 1 (host POSIX shell) produces the string adb joins and sends to the device.
    const hostArg = execFileSync('/bin/sh', ['-c', `printf '%s' ${quoted}`], { encoding: 'utf8' });
    // Layer 2 (Android /system/bin/sh -c) evaluates that joined command string.
    const deviceArg = execFileSync('/bin/sh', ['-c', `printf '%s' ${hostArg}`], { encoding: 'utf8' });
    expect(deviceArg).toBe(raw);
  });
});

describe('readUsbDebuggingState', () => {
  it('maps boolean policies.usbDebugging values and absent states accurately', () => {
    expect(readUsbDebuggingState({ policies: { usbDebugging: false } })).toBe('block');
    expect(readUsbDebuggingState({ policies: { usbDebugging: true } })).toBe('on');
    expect(readUsbDebuggingState({ policies: {} })).toBe('unmanaged');
    expect(readUsbDebuggingState({ policies: null })).toBe('unmanaged');
    expect(readUsbDebuggingState({})).toBe('unmanaged');
    expect(readUsbDebuggingState(null)).toBe('unknown');
    expect(readUsbDebuggingState(undefined)).toBe('unknown');
  });
});
