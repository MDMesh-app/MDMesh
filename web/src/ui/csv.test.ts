import { afterEach, describe, expect, it, vi } from 'vitest';
import { csvField, downloadCsv, toCsv } from './csv';

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe('csvField', () => {
  it('returns empty string for null and undefined, and stringifies primitives', () => {
    expect(csvField(null)).toBe('');
    expect(csvField(undefined)).toBe('');
    expect(csvField('')).toBe('');
    expect(csvField(42)).toBe('42');
    expect(csvField(0)).toBe('0');
    expect(csvField(true)).toBe('true');
    expect(csvField(false)).toBe('false');
  });

  it('quotes commas, double quotes, CR and LF per RFC 4180', () => {
    expect(csvField('plain')).toBe('plain');
    expect(csvField('a,b')).toBe('"a,b"');
    expect(csvField('say "hi"')).toBe('"say ""hi"""');
    expect(csvField('line1\nline2')).toBe('"line1\nline2"');
    expect(csvField('line1\r\nline2')).toBe('"line1\r\nline2"');
  });

  it('neutralizes leading spreadsheet formula triggers (=, +, -, @, tab, CR) and whitespace before them', () => {
    expect(csvField('=CMD()')).toBe("'=CMD()");
    expect(csvField('+1+2')).toBe("'+1+2");
    expect(csvField('-1-2')).toBe("'-1-2");
    expect(csvField('@SUM(A1:A2)')).toBe("'@SUM(A1:A2)");
    expect(csvField('\t=1')).toBe("'\t=1");
    expect(csvField('\r=1')).toBe(`"'\r=1"`);
    expect(csvField(' =1+1')).toBe("' =1+1");
    expect(csvField('  +cmd')).toBe("'  +cmd");
    expect(csvField('\u00A0@SUM(A1)')).toBe("'\u00A0@SUM(A1)");
    expect(csvField('\n=HYPERLINK("http://x")')).toBe(`"'\n=HYPERLINK(""http://x"")"`);
    expect(csvField('=1,"2"')).toBe(`"'=1,""2"""`);
  });

  it('leaves non-formula values and normal leading spaces untouched', () => {
    expect(csvField('a=b+c-d@e')).toBe('a=b+c-d@e');
    expect(csvField('  padded text')).toBe('  padded text');
  });
});

describe('toCsv', () => {
  it('formats headers and rows with CRLF line endings and a trailing CRLF', () => {
    expect(
      toCsv(
        ['name', 'value', 'active'],
        [
          ['Alpha, 1', '=2+2', true],
          ['Beta "B"', null, false],
        ],
      ),
    ).toBe('name,value,active\r\n"Alpha, 1",\'=2+2,true\r\n"Beta ""B""",,false\r\n');
  });

  it('formats header-only CSV when rows is empty', () => {
    expect(toCsv(['a', 'b'], [])).toBe('a,b\r\n');
  });
});

describe('downloadCsv', () => {
  it('creates a UTF-8 BOM blob, clicks a temporary download link, and defers object URL revocation', async () => {
    vi.useFakeTimers();
    let capturedBlob: Blob | null = null;
    const createObjectURL = vi.spyOn(URL, 'createObjectURL').mockImplementation((obj) => {
      capturedBlob = obj as Blob;
      return 'blob:test-csv';
    });
    const revokeObjectURL = vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {});
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
      expect(this.isConnected).toBe(true);
      expect(this.download).toBe('fleet.csv');
      expect(this.href).toBe('blob:test-csv');
    });

    downloadCsv('fleet.csv', 'number\r\nD-1\r\n');

    expect(createObjectURL).toHaveBeenCalledTimes(1);
    expect(click).toHaveBeenCalledTimes(1);
    expect(document.querySelector('a[download="fleet.csv"]')).toBeNull();
    expect(revokeObjectURL).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1000);
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:test-csv');
    expect(capturedBlob).not.toBeNull();
    expect(capturedBlob!.type).toBe('text/csv;charset=utf-8');
    // Read raw bytes to verify UTF-8 BOM (0xEF 0xBB 0xBF) is present at the start.
    const bytes = new Uint8Array(await capturedBlob!.arrayBuffer());
    expect([...bytes.slice(0, 3)]).toEqual([0xef, 0xbb, 0xbf]);
    expect(new TextDecoder().decode(bytes.slice(3))).toBe('number\r\nD-1\r\n');
  });
});
