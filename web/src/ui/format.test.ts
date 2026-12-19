import { describe, expect, it } from 'vitest';
import { fmtDate } from './format';

describe('fmtDate', () => {
  const day = (y: number, m: number, d: number) => new Date(y, m - 1, d).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' });

  it('writes an ISO date as that day, wherever the browser is', () => {
    // West of UTC, the date read as UTC midnight would be the day before.
    const tz = process.env.TZ;
    try {
      for (const zone of ['America/Los_Angeles', 'UTC', 'Pacific/Kiritimati']) {
        process.env.TZ = zone;
        expect(fmtDate('2026-11-04')).toBe(day(2026, 11, 4));
        expect(fmtDate('2026-01-01')).toBe(day(2026, 1, 1));
      }
    } finally {
      if (tz === undefined) delete process.env.TZ;
      else process.env.TZ = tz;
    }
  });

  it('writes an ISO time as its day here', () => {
    const t = '2026-10-22T09:30:00Z';
    const d = new Date(t);
    expect(fmtDate(t)).toBe(day(d.getFullYear(), d.getMonth() + 1, d.getDate()));
  });

  it('gives null for nothing or what it cannot read', () => {
    expect(fmtDate(null)).toBeNull();
    expect(fmtDate(undefined)).toBeNull();
    expect(fmtDate('')).toBeNull();
    expect(fmtDate('soon')).toBeNull();
  });
});
