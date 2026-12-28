import { describe, expect, it } from 'vitest';
import { compareAgentVersions, compareSemver, isOutdatedAgentVersion, parseSemver } from './semver';

describe('semver', () => {
  it('parses valid versions and rejects empty or malformed segments without coercing "" to 0', () => {
    expect(parseSemver('0.7.0')).toEqual({ core: [0, 7, 0], prerelease: null });
    expect(parseSemver('v0.7.0-rc.1+42')).toEqual({ core: [0, 7, 0], prerelease: ['rc', '1'] });
    expect(parseSemver(' 1.2 ')).toEqual({ core: [1, 2], prerelease: null });

    for (const bad of ['', '   ', '0..7', '.7.0', '0.7.', '0.7.0-', '0.7.0-rc..1', '0.7.0-.1', 'abc', null, undefined]) {
      expect(parseSemver(bad)).toBeNull();
    }
  });

  it('orders numeric segments, pre-releases below final, and pre-release identifiers per SemVer 2.0.0', () => {
    expect(compareSemver('0.6.5', '0.6.10')).toBe(-1);
    expect(compareSemver('0.9.0', '0.10.0')).toBe(-1);
    expect(compareSemver('0.7.0-rc.1', '0.7.0')).toBe(-1);
    expect(compareSemver('0.7.0', '0.7.0-rc.1')).toBe(1);
    expect(compareSemver('0.7.0-rc.1', '0.7.0-rc.2')).toBe(-1);
    expect(compareSemver('0.7.0-rc.2', '0.7.0-rc.10')).toBe(-1);
    expect(compareSemver('0.7.0-alpha', '0.7.0-beta')).toBe(-1);
    expect(compareSemver('0.7.0-1', '0.7.0-alpha')).toBe(-1);
    expect(compareSemver('0.7.0-alpha', '0.7.0-alpha.1')).toBe(-1);
    expect(compareSemver('v0.7.0+build.5', '0.7.0')).toBe(0);
    expect(compareSemver('0.7', '0.7.0')).toBe(0);
    expect(compareSemver('dev', '0.7.0')).toBeNull();
  });

  it('flags outdated versions strictly below latest including pre-releases', () => {
    expect(isOutdatedAgentVersion('0.7.0-rc.1', '0.7.0')).toBe(true);
    expect(isOutdatedAgentVersion('0.6.5', '0.6.10')).toBe(true);
    expect(isOutdatedAgentVersion('0.9.0', '0.10.0')).toBe(true);
    expect(isOutdatedAgentVersion('0.7.0', '0.7.0')).toBe(false);
    expect(isOutdatedAgentVersion('0.7.1', '0.7.0')).toBe(false);
    expect(isOutdatedAgentVersion('', '0.7.0')).toBe(false);
    expect(isOutdatedAgentVersion('dev', '0.7.0')).toBe(false);
  });

  it('provides a total sort order with valid semver above non-semver text', () => {
    const unsorted = ['0.9.0', '0.7.0-rc.2', '0.6.10', 'custom', '0.7.0', '0.10.0', '0.6.5', '0.7.0-rc.1'];
    expect([...unsorted].sort(compareAgentVersions)).toEqual([
      'custom',
      '0.6.5',
      '0.6.10',
      '0.7.0-rc.1',
      '0.7.0-rc.2',
      '0.7.0',
      '0.9.0',
      '0.10.0',
    ]);
  });
});
