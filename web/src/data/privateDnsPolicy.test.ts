import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import type { Configuration } from '../api/configurations';
import {
  normalizePrivateDnsHostname,
  privateDnsChanged,
  readPrivateDnsPolicy,
  validatePrivateDnsInput,
  writePrivateDnsPolicy,
} from './privateDnsPolicy';

interface VectorFile {
  version: number;
  valid: Array<{ name: string; input: unknown; expected: unknown }>;
  invalid: Array<{ name: string; input: unknown }>;
}

const VECTORS = JSON.parse(
  readFileSync(resolve(__dirname, '../../../proto/vectors/private-dns.json'), 'utf8'),
) as VectorFile;

describe('proto/vectors/private-dns.json parity', () => {
  it('accepts every valid vector, matches expected canonical shape, and round-trips', () => {
    expect(VECTORS.version).toBe(1);
    expect(VECTORS.valid.length).toBeGreaterThan(0);
    for (const entry of VECTORS.valid) {
      const res = validatePrivateDnsInput(entry.input);
      expect(res.valid, `expected valid: ${entry.name}`).toBe(true);
      expect(res.normalized, `canonical mismatch: ${entry.name}`).toEqual(entry.expected);
      const roundTrip = validatePrivateDnsInput(res.normalized);
      expect(roundTrip.valid, `round-trip valid: ${entry.name}`).toBe(true);
      expect(roundTrip.normalized, `round-trip canonical: ${entry.name}`).toEqual(entry.expected);
    }
  });

  it('rejects every invalid vector', () => {
    expect(VECTORS.invalid.length).toBeGreaterThan(0);
    for (const entry of VECTORS.invalid) {
      const res = validatePrivateDnsInput(entry.input);
      expect(res.valid, `expected invalid: ${entry.name}`).toBe(false);
      expect(res.errorKey, `expected errorKey: ${entry.name}`).toBeTruthy();
    }
  });
});

describe('privateDnsPolicy helpers', () => {
  it('maps specific validation errors to the server error keys', () => {
    expect(validatePrivateDnsInput({})).toEqual({ valid: true, normalized: null });
    expect(validatePrivateDnsInput({ mode: 'off' }).errorKey).toBe('error.policies.privateDns.mode.invalid');
    expect(validatePrivateDnsInput({ mode: 'hostname' }).errorKey).toBe('error.policies.privateDns.host.required');
    expect(validatePrivateDnsInput({ mode: 'opportunistic', host: 'dns.google' }).errorKey).toBe(
      'error.policies.privateDns.host.forbidden',
    );
    expect(validatePrivateDnsInput({ mode: 'hostname', host: '1.1.1.1' }).errorKey).toBe(
      'error.policies.privateDns.host.invalid',
    );
    expect(validatePrivateDnsInput({ mode: 'opportunistic', lock: 'yes' }).errorKey).toBe(
      'error.policies.privateDns.lock.invalid',
    );
  });

  it('normalizes hostnames using ASCII folding only', () => {
    expect(normalizePrivateDnsHostname('DNS.QUAD9.NET')).toBe('dns.quad9.net');
    expect(normalizePrivateDnsHostname('dns.quad9.net:853')).toBeNull();
    expect(normalizePrivateDnsHostname('https://dns.quad9.net')).toBeNull();
  });

  it('reads, writes, clears, and tracks changes cleanly', () => {
    const base: Pick<Configuration, 'policies'> = { policies: {} };
    const set = writePrivateDnsPolicy(base, { mode: 'hostname', host: 'DNS.Google', lock: true });
    expect(readPrivateDnsPolicy(set)).toEqual({ mode: 'hostname', host: 'DNS.Google', lock: true });
    expect(privateDnsChanged(base, set)).toBe(true);

    // Case-only difference on an already-saved hostname is canonicalized to equal.
    expect(
      privateDnsChanged(
        { policies: { privateDns: { mode: 'hostname', host: 'dns.google', lock: true } } },
        set,
      ),
    ).toBe(false);

    const cleared = writePrivateDnsPolicy(set, null);
    expect(cleared.policies).toEqual({});
    expect(privateDnsChanged(base, cleared)).toBe(false);
  });
});
