// A table wrapper that scrolls sideways is a Tab stop, named after the table it scrolls.
import { act, renderHook } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { narrowBox } from '../test/layout';
import { scrollStopProps, useScrollStop } from './Table';

describe('scrollStopProps', () => {
  it('is nothing while the table fits', () => {
    expect(scrollStopProps(false, 'Devices')).toEqual({});
  });

  it('names the region after the table’s aria-label', () => {
    expect(scrollStopProps(true, 'Devices')).toEqual({ tabIndex: 0, role: 'region', 'aria-label': 'Scrollable: Devices' });
  });

  it('points at the table’s label when the table is named by aria-labelledby', () => {
    expect(scrollStopProps(true, undefined, 'apps-heading')).toEqual({ tabIndex: 0, role: 'region', 'aria-labelledby': 'apps-heading' });
  });

  it('falls back to a generic name', () => {
    expect(scrollStopProps(true)).toEqual({ tabIndex: 0, role: 'region', 'aria-label': 'Scrollable table' });
  });
});

describe('useScrollStop', () => {
  // A table's rows gained a link while its wrapper had focus: the stop went, and focus fell to the page body.
  it('stays a stop while it has focus, and goes once focus leaves', () => {
    const resize = narrowBox(300);
    const wrap = document.createElement('div');
    wrap.className = 'v2-tablewrap';
    wrap.tabIndex = 0;
    const outside = document.createElement('button');
    document.body.append(wrap, outside);
    const { result } = renderHook(() => useScrollStop({ current: wrap }));
    expect(result.current).toBe(true);

    wrap.focus();
    const link = document.createElement('a');
    link.href = '/devices/WH-1';
    wrap.append(link);
    resize(300);
    expect(result.current).toBe(true);

    act(() => outside.focus());
    expect(result.current).toBe(false);
    wrap.remove();
    outside.remove();
  });
});
