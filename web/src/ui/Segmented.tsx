import { useLayoutEffect, useRef, useState, type KeyboardEvent, type ReactNode, type RefObject } from 'react';
import { flushSync } from 'react-dom';
import { cx } from './cx';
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

/**
 * Whether a segmented track fits its options, by measure: the options' own widths, gaps and the track's padding against
 * the width the track gets. Too narrow, it becomes a dropdown drawn at the options' width (capped by its container,
 * as the track is), so the box is the same size either way and the switch moves nothing; it turns back once that box
 * is as wide as the options need. Both directions run before the browser paints.
 */
function useFitsOrSelect(ref: RefObject<HTMLDivElement | null>) {
  const [state, setState] = useState<{ on: boolean; width?: number }>({ on: false });
  const check = useRef((_resized?: boolean) => {});
  // `resized`: called back by the observer, after layout but before paint, where only flushSync renders in time.
  check.current = (resized = false) => {
    const el = ref.current;
    if (!el) return;
    const box = el.getBoundingClientRect().width;
    if (state.on) {
      // Growing back may change the box's size, which the observer must see in the next frame, not this one.
      if (state.width !== undefined && box >= state.width - 0.5) setState({ on: false });
      return;
    }
    const opts = Array.from(el.children) as HTMLElement[];
    const css = getComputedStyle(el);
    const px = (v: string) => parseFloat(v) || 0;
    const need =
      opts.reduce((w, o) => w + o.getBoundingClientRect().width, 0) +
      px(css.columnGap) * Math.max(0, opts.length - 1) +
      px(css.paddingLeft) + px(css.paddingRight) + px(css.borderLeftWidth) + px(css.borderRightWidth);
    // A sub-pixel over is rounding, not an option past the edge.
    if (need <= box + 0.5) return;
    const next = { on: true, width: Math.ceil(need) };
    if (resized) flushSync(() => setState(next));
    else setState(next);
  };
  useLayoutEffect(() => check.current());
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el || typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver(() => check.current(true));
    ro.observe(el);
    return () => ro.disconnect();
  }, [ref]);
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
  const asSelect = useFitsOrSelect(track);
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
    refs.current[next]?.focus();
    // Always report the focused option: comparing with the last render's selection drifts when the parent's
    // state lands asynchronously (e.g. the theme switch runs inside a view transition). Parents ignore repeats.
    onChange(options[next].value);
  };

  const box = cx('v2-seg', `v2-seg--${size === 'lg' ? 'md' : size}`, className);
  // The same element in both forms, so the box keeps its size and place (and its resize observer) as it switches.
  if (asSelect.on) {
    return (
      <div ref={track} className={cx(box, 'v2-seg--select')} style={{ width: asSelect.width }}>
        <Select
          id={id}
          size={size === 'sm' ? 'sm' : 'md'}
          disabled={disabled}
          // Nothing chosen: the Select's placeholder, its first option drawn faint.
          value={selectedIndex >= 0 ? String(selectedIndex) : ''}
          onChange={(e) => onChange(options[Number(e.target.value)].value)}
          {...aria}
        >
          {options.map((o, i) => (
            <option key={i} value={String(i)} disabled={o.disabled}>
              {o.icon}
              {o.label}
              {o.count !== undefined && o.count !== null ? <span className="v2-seg__count"> {o.count}</span> : null}
            </option>
          ))}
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
      {...aria}
    >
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
              if (!on) onChange(o.value);
            }}
            onKeyDown={(e) => onKeyDown(e, i)}
          >
            {o.icon ? <span className="v2-seg__icon">{o.icon}</span> : null}
            {o.count !== undefined && o.count !== null ? (
              // One inline run, so label and count are a text space apart (boards), not the option's 6px icon gap.
              <span>
                {o.label} <span className="v2-seg__count">{o.count}</span>
              </span>
            ) : (
              o.label
            )}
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
