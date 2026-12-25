import { useLayoutEffect, useRef, type CSSProperties } from 'react';
import { cx } from './cx';
import './Bars.css';

/**
 * Fill colours: status dots, `idle` = offline grey, `pending` = not-reported grey (#D6DAE1), `neutral` = text grey,
 * `track` = empty (shows the track: rollout devices still waiting).
 */
export type BarTone = 'ok' | 'warn' | 'alert' | 'idle' | 'pending' | 'neutral' | 'ink' | 'track';

export interface BarSegment {
  value: number;
  tone: BarTone;
}

/**
 * - `fleet`: 12px tall, 3px gaps, 6px outer ends and 2px inner corners (Overview fleet bar)
 * - `config`: 6px tall, 2px gaps, r3 segments (per-configuration sync bars, rollout cohorts)
 */
export type StackedBarVariant = 'fleet' | 'config';

export interface StackedBarProps {
  segments: ReadonlyArray<BarSegment>;
  /** Accessible summary ("211 online, 14 need attention, 23 offline"). Omit only when the numbers are printed next to it. */
  label?: string;
  variant?: StackedBarVariant;
  /** Grey track behind the segments (configuration cards, rollout). */
  track?: boolean;
  className?: string;
  /** Segments glide to their new share when the numbers change (a saved configuration's devices reporting). */
  grow?: boolean;
}

function sameShares(a: ReadonlyMap<string, number>, b: ReadonlyMap<string, number>): boolean {
  if (a.size !== b.size) return false;
  for (const [k, v] of a) if (!b.has(k) || Math.abs(b.get(k)! - v) > 1e-9) return false;
  return true;
}

/** Where flex puts each segment: its share of the width left after the gaps, in order, a gap apart. */
function places(shares: ReadonlyMap<string, number>, width: number, gap: number) {
  const free = width - gap * (shares.size - 1);
  const out = new Map<string, { left: number; width: number }>();
  let x = 0;
  for (const [k, share] of shares) {
    out.set(k, { left: x, width: share * free });
    x += share * free + gap;
  }
  return out;
}

/** Where a segment is drawn now: its box, moved and scaled by a glide it may still be in (Bars.css: origin left). */
function drawn(seg: HTMLElement, box: { left: number; width: number }) {
  const m = /^matrix\(([^)]+)\)$/.exec(getComputedStyle(seg).transform);
  if (!m) return box;
  const [a, , , , e] = m[1].split(',').map(Number);
  return { left: box.left + e, width: box.width * a };
}

/** Proportional segments. With `label` it is `role="img"`; without, it is hidden from assistive tech. */
export function StackedBar({ segments, label, variant = 'config', track, className, grow }: StackedBarProps) {
  const shown = segments.filter((s) => s.value > 0);
  // A key per segment that stays with its tone as others come and go ("ok", "warn", a second "warn" as "warn2").
  const seen: Record<string, number> = {};
  const keys = shown.map((s) => s.tone + ((seen[s.tone] = (seen[s.tone] ?? 0) + 1) > 1 ? seen[s.tone] : ''));
  const ref = useRef<HTMLDivElement>(null);
  // Each segment's share of the total, from the numbers: whether to glide is decided by the data, never by layout.
  const shares = useRef<Map<string, number> | null>(null);
  // FLIP: when the numbers change, each segment starts where it was drawn and moves to its new place by transform
  // alone (no layout animates); the transition is in Bars.css, so reduced motion makes it instant. A resize or a
  // re-render with the same shares does nothing, and reads no layout.
  useLayoutEffect(() => {
    const bar = ref.current;
    if (!grow || !bar) return;
    const sum = shown.reduce((a, s) => a + s.value, 0);
    const now = new Map(keys.map((k, i) => [k, shown[i].value / sum]));
    const before = shares.current;
    shares.current = now;
    if (!before || sameShares(before, now)) return;
    // Both layouts on the bar as it is now: flex shares of its width less the gaps between segments.
    const cs = getComputedStyle(bar);
    const inner = bar.clientWidth - (parseFloat(cs.paddingLeft) || 0) - (parseFloat(cs.paddingRight) || 0);
    const gap = parseFloat(cs.columnGap) || 0;
    const was = places(before, inner, gap);
    const is = places(now, inner, gap);
    // Where each segment is drawn now, all read before any is moved: a poll mid-glide starts the next glide from
    // there, not from the box the running one is leaving.
    const glides = (Array.from(bar.children) as HTMLElement[]).flatMap((seg) => {
      const key = seg.dataset.key!;
      const to = is.get(key);
      if (!to?.width) return [];
      const box = was.get(key);
      return [{ seg, to, from: box ? drawn(seg, box) : { left: to.left, width: 0 } }];
    });
    for (const { seg, to, from } of glides) {
      seg.style.transition = 'none';
      seg.style.transform = `translateX(${from.left - to.left}px) scaleX(${from.width / to.width})`;
      void seg.offsetWidth;
      seg.style.transition = '';
      seg.style.transform = '';
    }
  });
  return (
    <div
      ref={ref}
      role={label ? 'img' : undefined}
      aria-label={label}
      aria-hidden={label ? undefined : true}
      className={cx('v2-stack', `v2-stack--${variant}`, track && 'v2-stack--track', grow && 'v2-stack--grow', className)}
    >
      {shown.map((s, i) => (
        <span
          key={keys[i]}
          data-key={keys[i]}
          className={cx('v2-stack__seg', `v2-bar--${s.tone}`)}
          style={{ flex: `${s.value} 1 0` }}
        />
      ))}
    </div>
  );
}

export interface ProgressBarProps {
  /** 0-100. */
  value: number;
  tone?: BarTone;
  /** Accessible name; renders role="progressbar" with aria-valuenow. Omit for decorative bars next to a number. */
  label?: string;
  /**
   * - `md`: 6px, r3, full width (Overview agent versions)
   * - `mini`: 40×6 r3 (Devices table battery) · `micro`: up to 48×4 r2 (device card battery)
   */
  size?: 'md' | 'mini' | 'micro';
  className?: string;
  style?: CSSProperties;
}

/** Single fill on a #EEF0F3 track. */
export function ProgressBar({ value, tone = 'ok', label, size = 'md', className, style }: ProgressBarProps) {
  const pct = Math.max(0, Math.min(100, value));
  return (
    <div
      role={label ? 'progressbar' : undefined}
      aria-label={label}
      aria-valuenow={label ? Math.round(pct) : undefined}
      aria-valuemin={label ? 0 : undefined}
      aria-valuemax={label ? 100 : undefined}
      aria-hidden={label ? undefined : true}
      className={cx('v2-progress', `v2-progress--${size}`, className)}
      style={style}
    >
      <span className={cx('v2-progress__fill', `v2-bar--${tone}`)} style={{ width: `${pct}%` }} />
    </div>
  );
}

/** Battery colour rule from the boards: < 15% alert, < 40% warn, otherwise neutral grey. */
// eslint-disable-next-line react-refresh/only-export-components
export function batteryTone(pct: number): BarTone {
  return pct < 15 ? 'alert' : pct < 40 ? 'warn' : 'neutral';
}
