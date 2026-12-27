import type { HTMLAttributes, Key, ReactNode } from 'react';
import { FormattedMessage } from 'react-intl';
import { StackedBar } from './Bars';
import { cx } from './cx';
import './Steps.css';

/* ------------------------------------------------------------------------------------------------------------
   One step language for the console, with no numbered circles: a step is told by its title. Either a quiet
   "Step 1 of 2" eyebrow above the title (card headers, the inline progress stepper), or an icon tile before it
   that says what the step is about (the rollout's stages). Numbered instructions keep a quiet numeral per line.
   ------------------------------------------------------------------------------------------------------------ */

export type IconTileTone = 'plain' | 'ink' | 'ok';

/** An icon on a small tonal square (28px, or 22px for `sm`): a step title's mark, or a short point's. */
export function IconTile({
  icon,
  size = 'md',
  tone = 'plain',
  className,
}: {
  icon: ReactNode;
  size?: 'sm' | 'md';
  tone?: IconTileTone;
  className?: string;
}) {
  return (
    <span className={cx('v2-icontile', size === 'sm' && 'v2-icontile--sm', tone !== 'plain' && `is-${tone}`, className)} aria-hidden="true">
      {icon}
    </span>
  );
}

export interface StepTitleProps extends HTMLAttributes<HTMLDivElement> {
  /** The step's number: shown as a "Step 1 of 2" eyebrow above the title. */
  n?: number;
  /** How many steps there are; without it the eyebrow reads "Step 1". */
  of?: number;
  /** An icon tile before the title, in place of a number. */
  icon?: ReactNode;
  tone?: IconTileTone;
  /** The title (and anything under it, such as a card's subtitle). */
  children: ReactNode;
}

/** A step's title with its mark: an icon tile before it, a "Step 1 of 2" eyebrow above it, or both. */
export function StepTitle({ n, of, icon, tone, children, className, ...rest }: StepTitleProps) {
  return (
    <div className={cx('v2-steptitle', className)} {...rest}>
      {icon ? <IconTile icon={icon} tone={tone} /> : null}
      <div className="v2-steptitle__text">
        {n !== undefined ? (
          <span className="v2-eyebrow">
            {of !== undefined ? (
              <FormattedMessage id="ui.steps.stepOf" defaultMessage="Step {n} of {of}" values={{ n, of }} />
            ) : (
              <FormattedMessage id="ui.steps.step" defaultMessage="Step {n}" values={{ n }} />
            )}
          </span>
        ) : null}
        {children}
      </div>
    </div>
  );
}

/* ------------------------------------------------------------------------------------------------------------
   Stepper ("STEP 2 OF 3 / Check details")
   ------------------------------------------------------------------------------------------------------------ */

export interface StepperProps {
  steps: ReadonlyArray<ReactNode>;
  /** 0-based index of the current step; past the last one, every step is done. */
  current: number;
  'aria-label'?: string;
  className?: string;
}

/** Inline progress: "Step 2 of 3" over the current step's label (`aria-current="step"`), or "Done" once all are. */
export function Stepper({ steps, current, className, 'aria-label': ariaLabel = 'Progress' }: StepperProps) {
  const done = current >= steps.length;
  return (
    <StepTitle
      role="group"
      aria-label={ariaLabel}
      n={Math.min(current + 1, steps.length)}
      of={steps.length}
      className={cx('v2-stepper', className)}
    >
      {done ? (
        <span className="v2-stepper__now is-done">
          <FormattedMessage id="ui.steps.done" defaultMessage="Done" />
        </span>
      ) : (
        <span className="v2-stepper__now" aria-current="step">
          {steps[current]}
        </span>
      )}
    </StepTitle>
  );
}

/* ------------------------------------------------------------------------------------------------------------
   Rollout step cards ("[bird] Canary · In progress · 1 of 2 updated")
   ------------------------------------------------------------------------------------------------------------ */

export interface RolloutStep {
  key: Key;
  /** "Step 1": read by screen readers before the name. */
  step: ReactNode;
  /** "Canary", "Everyone else". */
  name: ReactNode;
  /** The stage's icon, on a tile before its name. */
  icon?: ReactNode;
  /** "In progress", "Waiting", "Done". */
  state: ReactNode;
  stateTone?: 'alert' | 'warn' | 'ok' | 'muted';
  /** The current step: on the card surface with a stronger edge and an ink tile; others sit on the sunken fill. */
  active?: boolean;
  /** Counts: done (green), busy (amber), waiting (track). */
  done: number;
  busy?: number;
  total: number | null;
  /** "of 2 updated"; defaults to `of ${total} updated`, or "of the rest of the fleet" when total is null. */
  ofLabel?: ReactNode;
  /** "PHN-0027 updated · PHN-0032 installing". */
  note?: ReactNode;
}

/** Grid of rollout step cards (auto-fit ≥ 260px), each titled by its stage's icon tile and name. */
export function RolloutSteps({ steps, className }: { steps: ReadonlyArray<RolloutStep>; className?: string }) {
  return (
    <ol className={cx('v2-rollout', className)}>
      {steps.map((s) => {
        const busy = s.busy ?? 0;
        const wait = s.total === null ? 1 : Math.max(0, s.total - s.done - busy);
        const of = s.ofLabel ?? (s.total === null ? 'of the rest of the fleet' : `of ${s.total} updated`);
        return (
          <li key={s.key} className={cx('v2-rollout__step', s.active && 'is-active')}>
            <div className="v2-rollout__head">
              <StepTitle icon={s.icon} tone={s.stateTone === 'ok' ? 'ok' : s.active ? 'ink' : 'plain'} className="v2-rollout__name">
                <span>
                  <span className="v2-visually-hidden">{s.step}: </span>
                  {s.name}
                </span>
              </StepTitle>
              <span className={cx('v2-rollout__state', `is-${s.stateTone ?? 'muted'}`)}>{s.state}</span>
            </div>
            <div className="v2-rollout__count">
              <span className="v2-rollout__done v2-num">{s.done}</span>
              <span className="v2-rollout__of">{of}</span>
            </div>
            <StackedBar
              track
              segments={[
                { value: s.done, tone: 'ok' },
                { value: busy, tone: 'warn' },
                { value: wait, tone: 'track' },
              ]}
            />
            {s.note ? <span className="v2-rollout__note">{s.note}</span> : null}
          </li>
        );
      })}
    </ol>
  );
}

/* ------------------------------------------------------------------------------------------------------------
   Numbered instructions
   ------------------------------------------------------------------------------------------------------------ */

/**
 * "1 Factory-reset the device…": a quiet numeral per line. `mark="rows"` sets "1." in the sentence's own type and
 * makes each step a row on inset rules, so a number can't drift from its line (the Overview's first-run list).
 */
export function NumberedSteps({
  steps,
  mark = 'numeral',
  className,
}: {
  steps: ReadonlyArray<ReactNode>;
  mark?: 'numeral' | 'rows';
  className?: string;
}) {
  return (
    <ol className={cx('v2-numsteps', mark === 'rows' && 'v2-numsteps--rows', className)}>
      {steps.map((s, i) => (
        <li key={i}>
          <span className="v2-numsteps__n" aria-hidden="true">
            {mark === 'rows' ? `${i + 1}.` : i + 1}
          </span>
          <span className="v2-numsteps__text">{s}</span>
        </li>
      ))}
    </ol>
  );
}
