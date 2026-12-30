import { useRef, type KeyboardEvent, type ReactNode } from 'react';
import { useIntl } from 'react-intl';
import { DEFAULT_SEGMENTS, type FieldDef, type TriSegment } from '../../data/configFields';
import { ChangedChip } from '../../ui';
import { cx } from '../../ui/cx';
import { keepInPlace } from '../../ui/keepInPlace';
import { AgentTag, FieldMore, MinApiTag } from './controls';
import './TriStateMatrix.css';

export type TriTone = 'none' | 'allow' | 'block';

/**
 * Resolves the semantic tone of one tri-state option:
 * - `null` -> neutral ("Not managed")
 * - inverted policies (`disable*`, where `true` means "Block" and `false` means "Allow") map `true -> block`, `false -> allow`
 * - standard policies (`true` = Allow / On, `false` = Block / Off) map `true -> allow`, `false -> block`
 */
function segmentTone(def: FieldDef, seg: TriSegment): TriTone {
  if (seg.value === null) return 'none';
  const inverted = def.key.startsWith('disable');
  if (inverted) return seg.value ? 'block' : 'allow';
  return seg.value ? 'allow' : 'block';
}

export interface TriStateMatrixItem {
  def: FieldDef;
  value: boolean | null | undefined;
  changed?: boolean;
  /** Optional custom help string overriding `def.help`. */
  help?: string;
  /** Full-width content under the row (e.g. PolicyHazardBanner, Callout). */
  below?: ReactNode;
}

export interface TriStateMatrixProps {
  items: ReadonlyArray<TriStateMatrixItem>;
  idPrefix: string;
  disabled?: boolean;
  onChange: (key: string, value: boolean | null) => void;
  className?: string;
}

/**
 * Compact segmented tri-state control with semantic active tones (`Not managed`, `Allow`/`On`, `Block`/`Off`),
 * `role="radiogroup"` + roving tabindex + arrow/Home/End keyboard operability, matching `ui/Segmented`.
 */
function TriStateControl({
  def,
  value,
  disabled,
  labelId,
  helpId,
  onChange,
}: {
  def: FieldDef;
  value: boolean | null | undefined;
  disabled?: boolean;
  labelId: string;
  helpId?: string;
  onChange: (next: boolean | null) => void;
}) {
  const intl = useIntl();
  const segments = def.segments ?? DEFAULT_SEGMENTS;
  const normalizedValue: boolean | null = value ?? null;
  const selectedIndex = segments.findIndex((s) => Object.is(s.value, normalizedValue));
  const refs = useRef<Array<HTMLButtonElement | null>>([]);
  const groupRef = useRef<HTMLDivElement>(null);

  const tabStop = !disabled ? (selectedIndex >= 0 ? selectedIndex : 0) : -1;

  const onKeyDown = (e: KeyboardEvent<HTMLButtonElement>, i: number) => {
    if (disabled) return;
    const n = segments.length;
    let next = -1;
    if (e.key === 'ArrowRight' || e.key === 'ArrowDown') next = (i + 1) % n;
    else if (e.key === 'ArrowLeft' || e.key === 'ArrowUp') next = (i - 1 + n) % n;
    else if (e.key === 'Home') next = 0;
    else if (e.key === 'End') next = n - 1;
    if (next < 0) return;
    e.preventDefault();
    refs.current[next]?.focus();
    keepInPlace(groupRef.current);
    onChange(segments[next].value);
  };

  return (
    <div
      ref={groupRef}
      role="radiogroup"
      aria-labelledby={labelId}
      aria-describedby={helpId}
      aria-disabled={disabled || undefined}
      className={cx('v2-tri-seg', disabled && 'is-disabled')}
    >
      {segments.map((seg, i) => {
        const on = i === selectedIndex;
        const tone = segmentTone(def, seg);
        const label = seg.labelMessage ? intl.formatMessage(seg.labelMessage) : seg.label;
        return (
          <button
            key={String(seg.value)}
            ref={(el) => {
              refs.current[i] = el;
            }}
            type="button"
            role="radio"
            aria-checked={on}
            tabIndex={i === tabStop ? 0 : -1}
            disabled={disabled}
            className={cx('v2-tri-seg__opt', on && 'is-selected', on && `is-on-${tone}`)}
            onClick={() => {
              if (!disabled && !on) {
                keepInPlace(groupRef.current);
                onChange(seg.value);
              }
            }}
            onKeyDown={(e) => onKeyDown(e, i)}
          >
            {label}
          </button>
        );
      })}
    </div>
  );
}

/**
 * Compact tri-state policy restriction matrix.
 * Renders a list of `type: 'tri'` configuration fields with hairline dividers, capability/API badges,
 * changed chips, semantic tri-state segmented controls, and optional inline hazard/warning callouts.
 */
export function TriStateMatrix({ items, idPrefix, disabled, onChange, className }: TriStateMatrixProps) {
  const intl = useIntl();
  return (
    <div className={cx('v2-tri-matrix', className)}>
      {items.map(({ def, value, changed, help: customHelp, below }) => {
        const labelId = `${idPrefix}-${def.key}`;
        const label = def.labelMessage ? intl.formatMessage(def.labelMessage) : def.label;
        const help = customHelp ?? (def.helpMessage ? intl.formatMessage(def.helpMessage) : def.help);
        const more = def.moreMessage ? intl.formatMessage(def.moreMessage) : def.more;
        const helpId = help ? `${labelId}-help` : undefined;
        return (
          <div key={def.key} className={cx('v2-tri-row', disabled && 'is-disabled')}>
            <div className="v2-tri-row__text">
              <div className="v2-tri-row__head">
                <span id={labelId} className="v2-tri-row__label">
                  {label}
                </span>
                {more ? <FieldMore label={label} more={more} /> : null}
                {def.agent ? <AgentTag version={def.agent} /> : null}
                {def.minApi ? <MinApiTag api={def.minApi} /> : null}
                {changed && !disabled ? <ChangedChip /> : null}
              </div>
              {help ? (
                <span id={helpId} className="v2-tri-row__help">
                  {help}
                </span>
              ) : null}
            </div>
            <div className="v2-tri-row__ctl">
              <TriStateControl
                def={def}
                value={value}
                disabled={disabled}
                labelId={labelId}
                helpId={helpId}
                onChange={(next) => onChange(def.key, next)}
              />
            </div>
            {below ? <div className="v2-tri-row__below">{below}</div> : null}
          </div>
        );
      })}
    </div>
  );
}
