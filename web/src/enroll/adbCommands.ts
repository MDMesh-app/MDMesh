// Pure helpers for the Console's ADB Device-Owner enrollment tab.
// Matches agent-android/app/src/main/kotlin/com/mdmesh/agent/provisioning/AdbEnrollReceiver.kt
// and agent-android/core/src/main/kotlin/com/mdmesh/core/provisioning/EnrollmentBundle.kt.

import type { Configuration } from '../api/configurations';

export const ADB_ENROLL_ACTION = 'com.mdmesh.agent.action.ADB_ENROLL';
export const ADMIN_RECEIVER_CLASS = 'com.mdmesh.agent.admin.AdminReceiver';
export const ADB_ENROLL_RECEIVER_CLASS = 'com.mdmesh.agent.provisioning.AdbEnrollReceiver';
export const EXTRA_SERVER_URL = 'com.mdmesh.SERVER_URL';
export const EXTRA_ENROLL_TOKEN = 'com.mdmesh.ENROLL_TOKEN';
export const DEFAULT_APK_FILENAME = 'mdmesh-agent.apk';
export const RELEASE_AGENT_PACKAGE = 'com.mdmesh.agent';
export const DEBUG_AGENT_PACKAGE = 'com.mdmesh.agent.debug';

export type UsbDebuggingState = 'block' | 'on' | 'unmanaged' | 'unknown';

export interface AdbCommandInput {
  /** Android applicationId (e.g. `com.mdmesh.agent` or `com.mdmesh.agent.debug`). */
  agentPackage: string;
  /** Server base URL (e.g. `https://mdm.example.com`). */
  serverUrl: string;
  /** Enrollment token minted by the server. */
  token: string;
  /** Local APK path passed to `adb install -r` (defaults to `mdmesh-agent.apk`). */
  apkFile?: string;
}

export interface AdbCommands {
  /** Step 1: install the agent APK. */
  install: string;
  /** Step 2: bind Device Owner using the full receiver class name. */
  setDeviceOwner: string;
  /** Step 3: deliver the DUMP-gated ADB_ENROLL broadcast with SERVER_URL and ENROLL_TOKEN extras. */
  broadcast: string;
  /** All three steps joined with newlines. */
  all: string;
}

/** Characters that neither a POSIX host shell nor Android's `/system/bin/sh` treats specially. */
const SAFE_BARE = /^[A-Za-z0-9_./:@+-]+$/;
/** Valid Android applicationId characters. */
const SAFE_PACKAGE = /^[A-Za-z0-9._]+$/;

/** POSIX single-quoting for one shell layer. */
export function posixQuote(value: string): string {
  return `'${value.replace(/'/g, "'\\''")}'`;
}

/**
 * Quotes a value passed through `adb shell <args...>` so both the host POSIX shell and Android's
 * `/system/bin/sh -c` receive the exact string.
 *
 * Safe tokens (standard URLs and tokens containing only `[A-Za-z0-9_./:@+-]`) need one quote layer;
 * anything with shell metacharacters, spaces, quotes, or empty text is quoted for the device shell
 * and wrapped again for the host shell.
 */
export function adbShellQuote(value: string): string {
  if (SAFE_BARE.test(value)) {
    return posixQuote(value);
  }
  const device = posixQuote(value);
  // Double-quote on the host when nothing inside expands in double quotes (`$`, `` ` ``, `"`, `\`, `!`, newline).
  if (!/[$`"\\!\n\r]/.test(device)) {
    return `"${device}"`;
  }
  return posixQuote(device);
}

/**
 * Formats an explicit Android component name (`<pkg>/<fqcn>`). Always uses the full class name
 * (never shorthand `/.Class`) so release (`com.mdmesh.agent`) and debug (`com.mdmesh.agent.debug`)
 * packages resolve identically.
 */
export function fullComponentName(agentPackage: string, fullClassName: string): string {
  const pkg = agentPackage.trim() || DEBUG_AGENT_PACKAGE;
  const component = `${pkg}/${fullClassName}`;
  return SAFE_PACKAGE.test(pkg) ? component : adbShellQuote(component);
}

/** Builds the three ADB Device-Owner enrollment commands and their combined script. */
export function buildAdbCommands(input: AdbCommandInput): AdbCommands {
  const apkFile = input.apkFile?.trim() || DEFAULT_APK_FILENAME;
  const apkArg = SAFE_BARE.test(apkFile) ? apkFile : posixQuote(apkFile);
  const adminComponent = fullComponentName(input.agentPackage, ADMIN_RECEIVER_CLASS);
  const enrollComponent = fullComponentName(input.agentPackage, ADB_ENROLL_RECEIVER_CLASS);

  const install = `adb install -r ${apkArg}`;
  const setDeviceOwner = `adb shell dpm set-device-owner ${adminComponent}`;
  const broadcast = [
    'adb shell am broadcast --include-stopped-packages',
    `-a ${ADB_ENROLL_ACTION}`,
    `-n ${enrollComponent}`,
    `--es ${EXTRA_SERVER_URL} ${adbShellQuote(input.serverUrl)}`,
    `--es ${EXTRA_ENROLL_TOKEN} ${adbShellQuote(input.token)}`,
  ].join(' ');

  return {
    install,
    setDeviceOwner,
    broadcast,
    all: [install, setDeviceOwner, broadcast].join('\n'),
  };
}

/**
 * Reads the post-enrollment `policies.usbDebugging` state from a configuration:
 * `false` -> `'block'`, `true` -> `'on'`, omitted/null -> `'unmanaged'`, missing config -> `'unknown'`.
 */
export function readUsbDebuggingState(
  config: Pick<Configuration, 'policies'> | null | undefined,
): UsbDebuggingState {
  if (!config) return 'unknown';
  const raw = config.policies?.usbDebugging;
  if (raw === false) return 'block';
  if (raw === true) return 'on';
  return 'unmanaged';
}
