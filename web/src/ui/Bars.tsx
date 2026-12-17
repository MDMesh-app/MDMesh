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

/** Proportional segments. With `label` it is `role="img"`; without, it is hidden from assistive tech. */
export function StackedBar({ segments, label, variant = 'config', track, className, grow }: StackedBarProps) {
  const shown = segments.filter((s) => s.value > 0);
  // A key per segment that stays with its tone as others come and go ("ok", "warn", a second "warn" as "warn2").
  const seen: Record<string, number> = {};
  const keys = shown.map((s) => s.tone + ((seen[s.tone] = (seen[s.tone] ?? 0) + 1) > 1 ? seen[s.tone] : ''));
  const ref = useRef<HTMLDivElement>(null);
  const shares = useRef(new Map<string, { left: number; width: number }>());
  // FLIP: each segment starts where it was drawn last and moves to its new place by transform alone (no layout
  // animates); the transition is in Bars.css, so reduced motion makes it instant. Places are layout (offset*, which
  // ignore a glide in flight) as shares of the bar, so a resize or a re-render with the same numbers doesn't glide.
  useLayoutEffect(() => {
    const bar = ref.current;
    if (!grow || !bar) return;
    const segs = Array.from(bar.children) as HTMLElement[];
    const total = bar.clientWidth;
    if (!total || !segs.length) return;
    const before = shares.current;
    const origin = segs[0].offsetLeft;
    shares.current = new Map();
    for (const seg of segs) {
      const now = { left: (seg.offsetLeft - origin) / total, width: seg.offsetWidth / total };
      shares.current.set(seg.dataset.key!, now);
      const was = before.get(seg.dataset.key!) ?? { left: now.left, width: 0 };
      // Less than a pixel either way is the same place (offset* round to whole pixels).
      if (before.size === 0 || !now.width || (Math.abs(was.left - now.left) * total < 1 && Math.abs(was.width - now.width) * total < 1)) continue;
      seg.style.transition = 'none';
      seg.style.transform = `translateX(${(was.left - now.left) * total}px) scaleX(${was.width / now.width})`;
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
