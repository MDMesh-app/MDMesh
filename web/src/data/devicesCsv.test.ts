import { describe, expect, it } from 'vitest';
import { DEVICES_CSV_HEADERS, devicesCsv, type DeviceCsvRow } from './devicesCsv';

const CONFIGS = {
  '3': { name: 'Warehouse, Main' },
  '4': { name: '=HYPERLINK("https://evil.example")' },
};

describe('devicesCsv', () => {
  it('exports all 20 columns in exact order, including agentVersion, multi-IMEI join, and ISO-8601 UTC timestamps', () => {
    const enrollTime = Date.UTC(2026, 0, 15, 8, 30, 0);
    const lastUpdate = Date.UTC(2026, 11, 20, 14, 45, 30);
    const wipedAt = Date.UTC(2026, 11, 21, 9, 0, 0);
    const lostAt = Date.UTC(2026, 11, 22, 10, 15, 0);
    const device: DeviceCsvRow = {
      id: 1,
      number: 'WH-001',
      description: 'Dock scanner "A"',
      configurationId: 3,
      androidVersion: '14',
      agentVersion: '0.7.0',
      serial: 'SN12345',
      reportedImeis: ['351111111111111', '352222222222222'],
      imei: '350000000000000',
      phone: '+15550100',
      publicIp: '198.51.100.7',
      kioskMode: true,
      mdmMode: false,
      enrollTime,
      lastUpdate,
      wipedAt,
      lostAt,
      hardwareId: 'hw-abc-123',
      custom1: 'Bay 4',
      custom2: 'Shift A',
      custom3: 'Notes, with comma',
    };

    const csv = devicesCsv([device], { configurations: CONFIGS, statusOf: () => 'online' });
    const lines = csv.split('\r\n');
    expect(lines[lines.length - 1]).toBe('');
    expect(lines[0]).toBe(DEVICES_CSV_HEADERS.join(','));
    expect(lines[0]).toBe(
      'number,description,status,configuration,androidVersion,agentVersion,serial,imei,phone,publicIp,kioskMode,mdmMode,enrolledAt,lastSeenAt,wipedAt,lostAt,hardwareId,custom1,custom2,custom3',
    );
    expect(lines[1]).toBe(
      [
        'WH-001',
        '"Dock scanner ""A"""',
        'online',
        '"Warehouse, Main"',
        '14',
        '0.7.0',
        'SN12345',
        '351111111111111; 352222222222222',
        "'+15550100",
        '198.51.100.7',
        'true',
        'false',
        '2026-01-15T08:30:00.000Z',
        '2026-12-20T14:45:30.000Z',
        '2026-12-21T09:00:00.000Z',
        '2026-12-22T10:15:00.000Z',
        'hw-abc-123',
        'Bay 4',
        'Shift A',
        '"Notes, with comma"',
      ].join(','),
    );
  });

  it('falls back from reportedImeis to imei to info.imei, trimming whitespace and empty values', () => {
    const rows: DeviceCsvRow[] = [
      { id: 1, number: 'D-1', reportedImeis: [], imei: ' 111 ' },
      { id: 2, number: 'D-2', reportedImeis: ['  '], info: { imei: ' 222 ' } },
      { id: 3, number: 'D-3', imei: '', info: { imei: '333' } },
      { id: 4, number: 'D-4', imei: '   ', info: { imei: '444' } },
      { id: 5, number: 'D-5', imei: '   ', info: { imei: '  ' } },
      { id: 6, number: 'D-6' },
    ];
    const lines = devicesCsv(rows, { configurations: {}, statusOf: () => 'offline' }).split('\r\n');
    const imeiIndex = DEVICES_CSV_HEADERS.indexOf('imei');
    expect(lines.slice(1, 7).map((l) => l.split(',')[imeiIndex])).toEqual(['111', '222', '333', '444', '', '']);
  });

  it('writes empty strings for absent, zero, negative, NaN, infinite, or out-of-range timestamps and missing fields', () => {
    const rows: DeviceCsvRow[] = [
      {
        id: 9,
        number: 'D-9',
        configurationId: 999,
        enrollTime: Number.NaN,
        lastUpdate: Number.POSITIVE_INFINITY,
        wipedAt: 1e20,
        lostAt: Number.NEGATIVE_INFINITY,
      },
      {
        id: 10,
        number: 'D-10',
        enrollTime: 0,
        lastUpdate: 0,
        wipedAt: -1000,
        lostAt: -1,
      },
    ];
    const lines = devicesCsv(rows, { configurations: CONFIGS, statusOf: () => 'offline' }).split('\r\n');
    expect(lines[1]).toBe('D-9,,offline,,,,,,,,,,,,,,,,,');
    expect(lines[2]).toBe('D-10,,offline,,,,,,,,,,,,,,,,,');
  });

  it('neutralizes formula injection in device and configuration fields', () => {
    const device: DeviceCsvRow = {
      id: 2,
      number: '=1+1',
      description: ' +cmd',
      configurationId: 4,
      serial: '-SN',
      custom1: '@SUM(A1)',
      custom2: '\ttab',
      custom3: '\rcr',
    };
    const lines = devicesCsv([device], { configurations: CONFIGS, statusOf: () => 'attention' }).split('\r\n');
    expect(lines[1]).toBe(
      [
        "'=1+1",
        "' +cmd",
        'attention',
        `"'=HYPERLINK(""https://evil.example"")"`,
        '',
        '',
        "'-SN",
        '',
        '',
        '',
        '',
        '',
        '',
        '',
        '',
        '',
        '',
        "'@SUM(A1)",
        "'\ttab",
        `"'\rcr"`,
      ].join(','),
    );
  });
});
