import { forwardRef, useCallback, useState, type KeyboardEvent, type ReactNode } from 'react';
import { defineMessages, useIntl } from 'react-intl';
import { Input, type InputProps } from './Input';
import { Tooltip } from './Tooltip';
import { IconCheckSmall, IconCrossSmall, IconDashSmall, IconEye, IconEyeOff } from './icons';
import { cx } from './cx';
import './Password.css';

export type PasswordInputProps = Omit<InputProps, 'type'> & {
  /**
   * The show/hide button's name. It stays the same while the button is `aria-pressed` (the pressed state says
   * whether the password shows), so give each field on a form its own: "Show new password", "Show PIN".
   */
  toggleLabel?: string;
};

const toggleMessages = defineMessages({
  name: { id: 'password.toggle.name', defaultMessage: 'Show password' },
  show: {
    id: 'password.toggle.show',
    defaultMessage: 'Show',
    description: 'Tooltip on the eye in a password or PIN field',
  },
  hide: {
    id: 'password.toggle.hide',
    defaultMessage: 'Hide',
    description: 'Tooltip on the eye in a password or PIN field',
  },
});

/**
 * Password field with a show/hide eye inside it, at the trailing edge: one box, the input's own border and focus
 * ring, and a ghost icon button that the text never runs under. Works inside <Field> like any Input. The button is
 * `aria-pressed`; its tooltip says what a click does next, in a word, so it reads right for a PIN as for a password.
 */
export const PasswordInput = forwardRef<HTMLInputElement, PasswordInputProps>(function PasswordInput(
  { size = 'lg', className, toggleLabel, ...rest },
  ref,
) {
  const intl = useIntl();
  const [shown, setShown] = useState(false);
  return (
    <span className={cx('v2-password', className)}>
      <Input ref={ref} type={shown ? 'text' : 'password'} size={size} spellCheck={false} {...rest} />
      <Tooltip content={intl.formatMessage(shown ? toggleMessages.hide : toggleMessages.show)}>
        <button
          type="button"
          className="v2-password__toggle"
          aria-label={toggleLabel ?? intl.formatMessage(toggleMessages.name)}
          aria-pressed={shown}
          disabled={rest.disabled}
          onClick={() => setShown((v) => !v)}
        >
          {shown ? <IconEyeOff size={16} /> : <IconEye size={16} />}
        </button>
      </Tooltip>
    </span>
  );
});

export interface Rule {
  key: string;
  label: ReactNode;
  /** true met, false not met, null not checked yet (nothing typed). */
  met: boolean | null;
}

/**
 * Marks for a RuleList. A rule turns ✓ as soon as it holds, but ✗ only once the person has left the field it checks
 * (`leave(field)` on that input's blur), so the list doesn't go red while they are still typing. Enter in a field
 * (`onEnter` on the form, or on the inputs) counts as leaving them all: the submit button is disabled while a rule
 * fails, so Enter would otherwise do nothing visible.
 * `mark(field, typed, met)`: null with nothing typed. `reset()` forgets the left fields (a dialog that closed).
 */
export function useRuleMarks() {
  const [left, setLeft] = useState<ReadonlySet<string>>(() => new Set());
  const [tried, setTried] = useState(false);
  const leave = useCallback((field: string) => setLeft((s) => (s.has(field) ? s : new Set(s).add(field))), []);
  const reset = useCallback(() => {
    setLeft(new Set());
    setTried(false);
  }, []);
  const onEnter = useCallback((e: KeyboardEvent<HTMLElement>) => {
    if (e.key === 'Enter' && e.target instanceof HTMLInputElement) setTried(true);
  }, []);
  const isLeft = (field: string) => tried || left.has(field);
  const mark = (field: string, typed: boolean, met: boolean): boolean | null =>
    !typed ? null : met ? true : isLeft(field) ? false : null;
  return { leave, mark, reset, onEnter, left: isLeft };
}

/**
 * Live password rules: small round tiles with ✓ (ok-soft / ok-ink) or ✗ (alert-soft / alert-ink),
 * text in the same ink; neutral dash until there is input. `aria-live="polite"`; point the inputs'
 * aria-describedby at its id.
 */
export function RuleList({ rules, id, className }: { rules: ReadonlyArray<Rule>; id?: string; className?: string }) {
  return (
    <ul id={id} aria-live="polite" className={cx('v2-rules', className)}>
      {rules.map((r) => {
        const state = r.met === null ? 'idle' : r.met ? 'ok' : 'alert';
        return (
          <li key={r.key} className={`is-${state}`}>
            <span className="v2-rules__tile" aria-hidden="true">
              {state === 'ok' ? <IconCheckSmall /> : state === 'alert' ? <IconCrossSmall size={10} strokeWidth={2} /> : <IconDashSmall size={10} />}
            </span>
            <span className="v2-visually-hidden">{state === 'ok' ? 'Met: ' : state === 'alert' ? 'Not met: ' : ''}</span>
            {r.label}
          </li>
        );
      })}
    </ul>
  );
}
