import { useLayoutEffect, useRef, useState, type KeyboardEvent, type ReactNode, type RefObject } from 'react';
import { flushSync } from 'react-dom';
import { cx } from './cx';
import { keepInPlace } from './keepInPlace';
import { Select } from './Input';
import './Segmented.css';

export type SegmentValue = string | number | boolean | null;

export interface SegmentOption<V extends SegmentValue> {
  value: V;
  label: ReactNode;
  /** Leading icon (lg size: the Devices Table/Cards switch). */
  icon?: ReactNode;
  /** Trailing count, e.g. "All 248" (tabular, secondary). */
  count?: ReactNode;
  disabled?: boolean;
  /** Accessible name when the label is not plain text. */
  ariaLabel?: string;
}

/**
 * Track height: `sm` (--control-sm: inside card headers and rows), `md` (--control-md, default: toolbars, forms). `lg` is deprecated and
 * renders as `md`.
 */
export type SegmentedSize = 'sm' | 'md' | 'lg';

export interface SegmentedProps<V extends SegmentValue> {
  options: ReadonlyArray<SegmentOption<V>>;
  /** Selected value. `undefined` (or a value no option has) selects nothing, e.g. an unset enum. */
  value: V | undefined;
  onChange: (value: V) => void;
  size?: SegmentedSize;
  /** Name the group with one of these two. */
  'aria-label'?: string;
  'aria-labelledby'?: string;
  'aria-describedby'?: string;
  disabled?: boolean;
  /** @deprecated Ignored: options no longer wrap, a track too narrow for them is a dropdown. Kept for extensions. */
  wrap?: boolean;
  className?: string;
  id?: string;
}

/** The width a row of options needs: theirs, the gaps between them, and the track's padding and border. */
function rowWidth(track: HTMLElement) {
  const opts = Array.from(track.children);
  const css = getComputedStyle(track);
  const px = (v: string) => parseFloat(v) || 0;
  return (
    opts.reduce((w, o) => w + o.getBoundingClientRect().width, 0) +
    px(css.columnGap) * Math.max(0, opts.length - 1) +
    px(css.paddingLeft) + px(css.paddingRight) + px(css.borderLeftWidth) + px(css.borderRightWidth)
  );
}

/**
 * Whether a segmented track fits its options, by measure: the width the options need against the width the track
 * gets. Too narrow, it becomes a dropdown. Both forms are drawn at the options' width (capped by their container), so
 * the box is the same size either way and the switch moves nothing.
 *
 * The need is always read from one element, an unseen copy of the row (`measure`) that both forms keep, and the box is
 * always the track drawn at that need, so the answer doesn't depend on which form is showing. (Measuring the live row
 * in one form and the copy in the other let the two disagree by a pixel and flip forever: React #185.) The row goes
 * when the box is short by more than half a pixel (rounding), and comes back only when the box holds the whole need:
 * the half-pixel between is hysteresis. A changed need is drawn first and decided on at the next check. Checks run on
 * mount, on every resize of the track or the copy, and when a font loads, all before paint.
 */
function useFitsOrSelect(ref: RefObject<HTMLDivElement | null>, measure: RefObject<HTMLDivElement | null>) {
  const [state, setState] = useState<{ on: boolean; width?: number }>({ on: false });
  const check = useRef((_resized?: boolean) => {});
  // `resized`: called back by the observer, after layout but before paint, where only flushSync renders in time.
  check.current = (resized = false) => {
    const el = ref.current;
    const row = measure.current;
    if (!el || !row) return;
    const need = rowWidth(row);
    const width = Math.ceil(need);
    let next: typeof state | null = null;
    if (width !== state.width) next = { on: state.on, width };
    else {
      const box = el.getBoundingClientRect().width;
      const on = state.on ? need > box : need > box + 0.5;
      if (on !== state.on) next = { on, width };
    }
    if (!next) return;
    const set = next;
    if (resized) flushSync(() => setState(set));
    else setState(set);
  };
  useLayoutEffect(() => check.current(), [state.on, state.width]);
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el || typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver(() => check.current(true));
    ro.observe(el);
    if (measure.current) ro.observe(measure.current);
    return () => ro.disconnect();
  }, [ref, measure]);
  useLayoutEffect(() => {
    const fonts = typeof document === 'undefined' ? undefined : document.fonts;
    if (!fonts?.addEventListener) return;
    const run = () => check.current();
    fonts.addEventListener('loadingdone', run);
    return () => fonts.removeEventListener('loadingdone', run);
  }, []);
  return state;
}

/**
 * Single-choice segmented control: `role="radiogroup"` with roving tabindex. Arrow keys move and select (radio
 * behaviour); Home/End jump to the ends. Selected = a raised segment (lighter fill and a shadow) with 500 ink text
 * (unselected: 400, text-2); a forced-colors rule adds an outline (colour alone never marks the choice). For filters
 * and view modes; navigation between views uses Tabs.
 *
 * When its options don't fit the width it has, it is a dropdown (the console's Select) with the same name,
 * description, value and options, in the same box, so nothing around it moves. It turns back once the box is as wide
 * as the options need.
 */
export function Segmented<V extends SegmentValue>({
  options,
  value,
  onChange,
  size = 'md',
  disabled,
  wrap,
  className,
  id,
  ...aria
}: SegmentedProps<V>) {
  void wrap;
  const refs = useRef<Array<HTMLButtonElement | null>>([]);
  const track = useRef<HTMLDivElement>(null);
  const measure = useRef<HTMLDivElement>(null);
  const asSelect = useFitsOrSelect(track, measure);
  const selectedIndex = options.findIndex((o) => Object.is(o.value, value));
  const enabled = (i: number) => !disabled && !options[i]?.disabled;
  const firstEnabled = options.findIndex((_, i) => enabled(i));
  const tabStop = selectedIndex >= 0 && enabled(selectedIndex) ? selectedIndex : firstEnabled;

  const move = (from: number, step: 1 | -1) => {
    const n = options.length;
    for (let k = 1; k <= n; k++) {
      const i = (from + step * k + n) % n;
      if (enabled(i)) return i;
    }
    return from;
  };

  const onKeyDown = (e: KeyboardEvent<HTMLButtonElement>, i: number) => {
    let next = -1;
    if (e.key === 'ArrowRight' || e.key === 'ArrowDown') next = move(i, 1);
    else if (e.key === 'ArrowLeft' || e.key === 'ArrowUp') next = move(i, -1);
    else if (e.key === 'Home') next = move(-1 + options.length, 1);
    else if (e.key === 'End') next = move(0, -1);
    if (next < 0) return;
    e.preventDefault();
    keepInPlace(track.current);
    refs.current[next]?.focus();
    // Always report the focused option: comparing with the last render's selection drifts when the parent's
    // state lands asynchronously (e.g. the theme switch runs inside a view transition). Parents ignore repeats.
    onChange(options[next].value);
  };

  const sizeClass = `v2-seg--${size === 'lg' ? 'md' : size}`;
  const box = cx('v2-seg', sizeClass, className);
  const hasCount = (o: SegmentOption<V>) => o.count !== undefined && o.count !== null;
  // An option's inside, the same in the row and in the dropdown's measuring copy of it.
  const body = (o: SegmentOption<V>) => (
    <>
      {o.icon ? <span className="v2-seg__icon">{o.icon}</span> : null}
      {hasCount(o) ? (
        // One inline run, so label and count are a text space apart (boards), not the option's 6px icon gap.
        <span>
          {o.label} <span className="v2-seg__count">{o.count}</span>
        </span>
      ) : (
        o.label
      )}
    </>
  );
  // The row as it would be drawn, unseen: the one element both forms measure the options' need on (useFitsOrSelect).
  // First in the track in both forms, so it stays the same element as they switch.
  const copy = (
    <div className="v2-seg__measure" aria-hidden="true">
      <div ref={measure} className={cx('v2-seg', sizeClass)}>
        {options.map((o, i) => (
          <span key={i} className={cx('v2-seg__opt', i === selectedIndex && 'is-selected')}>
            {body(o)}
          </span>
        ))}
      </div>
    </div>
  );
  const style = asSelect.width === undefined ? undefined : { width: asSelect.width };
  // The same element in both forms, so the box keeps its size and place (and its resize observer) as it switches.
  if (asSelect.on) {
    return (
      <div ref={track} className={cx(box, 'v2-seg--select')} style={style}>
        {copy}
        <Select
          id={id}
          size={size === 'sm' ? 'sm' : 'md'}
          disabled={disabled}
          // Nothing chosen: the Select's placeholder, its first option drawn faint.
          value={selectedIndex >= 0 ? String(selectedIndex) : ''}
          onChange={(e) => onChange(options[Number(e.target.value)].value)}
          {...aria}
        >
          {options.map((o, i) => {
            const shown = (
              <>
                {o.icon}
                {o.label}
                {hasCount(o) ? <span className="v2-seg__count"> {o.count}</span> : null}
              </>
            );
            // An option named apart from what it shows keeps that name here too, in the list and in the box.
            return (
              <option key={i} value={String(i)} disabled={o.disabled}>
                {o.ariaLabel ? (
                  <>
                    <span className="v2-visually-hidden">{o.ariaLabel}</span>
                    <span aria-hidden="true">{shown}</span>
                  </>
                ) : (
                  shown
                )}
              </option>
            );
          })}
        </Select>
      </div>
    );
  }

  return (
    <div
      ref={track}
      role="radiogroup"
      id={id}
      aria-disabled={disabled || undefined}
      className={box}
      style={style}
      {...aria}
    >
      {copy}
      {options.map((o, i) => {
        const on = i === selectedIndex;
        return (
          <button
            key={i}
            ref={(el) => {
              refs.current[i] = el;
            }}
            type="button"
            role="radio"
            aria-checked={on}
            aria-label={o.ariaLabel}
            tabIndex={i === tabStop ? 0 : -1}
            disabled={!enabled(i)}
            className={cx('v2-seg__opt', on && 'is-selected')}
            onClick={() => {
              if (on) return;
              keepInPlace(track.current);
              onChange(o.value);
            }}
            onKeyDown={(e) => onKeyDown(e, i)}
          >
            {body(o)}
          </button>
        );
      })}
    </div>
  );
}

/* ---------------------------------------------------------------------------------------------------------------
   Tri-state and two-state policy controls (configuration editor). Values follow web/src/data/configFields.ts:
   a tri field is boolean | null (null = Not managed); a flag field is boolean | null where null ≡ false.
   --------------------------------------------------------------------------------------------------------------- */

export interface PolicySegment {
  value: boolean | null;
  label: string;
}

/** Not managed / Allow / Block, true = allowed (configFields ALLOW_BLOCK). */
export const ALLOW_BLOCK_SEGMENTS: ReadonlyArray<PolicySegment> = [
  { value: null, label: 'Not managed' },
  { value: true, label: 'Allow' },
  { value: false, label: 'Block' },
];

export interface TriStateProps {
  /** Current value; `undefined` selects nothing. */
  value: boolean | null | undefined;
  onChange: (value: boolean | null) => void;
  /** Segments in display order. Pass the field's own (`field.segments`) so inverted policies keep their mapping. */
  segments?: ReadonlyArray<PolicySegment>;
  size?: SegmentedSize;
  disabled?: boolean;
  'aria-label'?: string;
  'aria-labelledby'?: string;
  'aria-describedby'?: string;
  className?: string;
}

/** "Not managed / Allow / Block" (or any three boolean|null segments). */
export function TriState({ segments = ALLOW_BLOCK_SEGMENTS, ...rest }: TriStateProps) {
  return <Segmented<boolean | null> options={segments} {...rest} />;
}

export interface TwoStateProps {
  /** Stored value; `null` is shown as `false` (flag fields: null ≡ false). */
  value: boolean | null | undefined;
  /** Receives the chosen boolean. Callers that must keep a stored null (configFields `flagOffValue`) map it there. */
  onChange: (value: boolean) => void;
  /** Labels as [label for true, label for false], shown in that order. Default Allow / Block. */
  labels?: [string, string];
  /** Show the `false` option first (e.g. kioskExit: "Hidden gesture" (off) before "Visible button" (on)). */
  falseFirst?: boolean;
  size?: SegmentedSize;
  disabled?: boolean;
  'aria-label'?: string;
  'aria-labelledby'?: string;
  'aria-describedby'?: string;
  className?: string;
}

/** Two-option variant for flag fields (Allow / Block, Show / Hide, …). */
export function TwoState({ value, onChange, labels = ['Allow', 'Block'], falseFirst, ...rest }: TwoStateProps) {
  const on: SegmentOption<boolean> = { value: true, label: labels[0] };
  const off: SegmentOption<boolean> = { value: false, label: labels[1] };
  const shown = value === undefined ? undefined : value === true;
  return <Segmented<boolean> options={falseFirst ? [off, on] : [on, off]} value={shown} onChange={onChange} {...rest} />;
}
