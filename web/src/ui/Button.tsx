import { forwardRef, type AnchorHTMLAttributes, type ButtonHTMLAttributes, type MouseEvent, type ReactNode } from 'react';
import { Link, type LinkProps } from 'react-router';
import { cx } from './cx';
import { Tooltip } from './Tooltip';
import './Button.css';

/**
 * - `primary`: the one main action of a page, card or dialog (ink fill)
 * - `secondary`: every other action (a tonal fill). `subtle` is the same (the device's remote-action tiles).
 * - `ghost`: quiet text action (toolbars, card headers, row actions): the same tonal fill, so it reads as a button
 *   at rest. In a dialog footer, the save bar or a notice's actions, beside a filled button, every quiet button
 *   (Cancel, Discard, Later) goes bare (Button.css).
 * - `danger`: a destructive action that opens a confirmation ("Delete"): red text on a red tint
 * - `danger-primary`: the confirmation of an irreversible action ("Factory reset", "Delete configuration"): red fill
 */
export type ButtonVariant = 'primary' | 'secondary' | 'danger' | 'danger-primary' | 'subtle' | 'ghost';

/**
 * Three heights (--control-sm / -md / -lg, 32 / 36 / 40), UI-size text: `sm` row actions, card footers, chips; `md`
 * the default (toolbars, card headers, forms); `lg` the page's primary action, dialog footers, sign-in. In the phone
 * layout every control reaches the 44px touch target.
 *
 * Deprecated (the v0.4 board sizes, kept for extensions): `xs` = `sm`; `xl`, `hero` = `lg`; `auth` = `lg` stretched
 * to the container's width.
 */
export type ButtonSize = 'sm' | 'md' | 'lg' | 'xs' | 'xl' | 'hero' | 'auth';

const SIZE: Record<ButtonSize, 'sm' | 'md' | 'lg'> = { xs: 'sm', sm: 'sm', md: 'md', lg: 'lg', xl: 'lg', hero: 'lg', auth: 'lg' };

interface CommonProps {
  variant?: ButtonVariant;
  size?: ButtonSize;
  /** Leading icon (an icon component element); its colour follows the variant. */
  icon?: ReactNode;
  /** Trailing icon, e.g. a chevron. */
  iconEnd?: ReactNode;
  /** @deprecated Every button label is 500 now; kept so existing callers compile. */
  strong?: boolean;
  /** Stretch to the container width. */
  block?: boolean;
}

function classes(
  { variant = 'secondary', size = 'md', block }: CommonProps,
  className?: string,
) {
  return cx('v2-btn', `v2-btn--${variant}`, `v2-btn--${SIZE[size]}`, (block || size === 'auth') && 'v2-btn--block', className);
}

function Inner({ icon, iconEnd, children }: { icon?: ReactNode; iconEnd?: ReactNode; children?: ReactNode }) {
  return (
    <>
      {icon ? <span className="v2-btn__icon">{icon}</span> : null}
      {children}
      {iconEnd ? <span className="v2-btn__icon v2-btn__icon--end">{iconEnd}</span> : null}
    </>
  );
}

export type ButtonProps = CommonProps &
  ButtonHTMLAttributes<HTMLButtonElement> & {
    /**
     * Waiting on what it started. It ignores clicks (and a form's submit) but stays focusable, so focus doesn't drop
     * to the page, unlike `disabled`.
     */
    pending?: boolean;
    /** The label while pending ("Saving"). Both labels take one cell, so the button keeps the wider one's width. */
    pendingLabel?: ReactNode;
    /**
     * Why it is disabled: shown on hover and read with the button. Pass it (undefined when there is none) wherever the
     * button can be disabled, so the button stays the same element as its state flips.
     */
    disabledReason?: ReactNode;
  };

/** Text button. Defaults to `type="button"` so it never submits a form by accident. */
export const Button = forwardRef<HTMLButtonElement, ButtonProps>(function Button(props, ref) {
  const {
    variant,
    size,
    icon,
    iconEnd,
    strong,
    block,
    className,
    children,
    type = 'button',
    pending,
    pendingLabel,
    disabledReason,
    onClick,
    ...rest
  } = props;
  const label =
    pendingLabel === undefined ? (
      children
    ) : (
      <span className="v2-btn__swap">
        <span className={cx(pending && 'is-off')} aria-hidden={pending || undefined}>
          {children}
        </span>
        <span className={cx(!pending && 'is-off')} aria-hidden={!pending || undefined}>
          {pendingLabel}
        </span>
      </span>
    );
  const button = (
    <button
      ref={ref}
      type={type}
      className={classes({ variant, size, strong, block }, cx(pending && 'is-pending', className))}
      aria-disabled={pending || undefined}
      onClick={pending ? (e: MouseEvent<HTMLButtonElement>) => e.preventDefault() : onClick}
      {...rest}
    >
      <Inner icon={icon} iconEnd={iconEnd}>{label}</Inner>
    </button>
  );
  if (!('disabledReason' in props)) return button;
  return <Tooltip content={rest.disabled ? disabledReason : undefined}>{button}</Tooltip>;
});

export type ButtonLinkProps = CommonProps & LinkProps;

/** A router link that looks like a button (e.g. "Enroll device" in a page header). */
export function ButtonLink({ variant, size, icon, iconEnd, strong, block, className, children, ...rest }: ButtonLinkProps) {
  return (
    <Link className={classes({ variant, size, strong, block }, className)} {...rest}>
      <Inner icon={icon} iconEnd={iconEnd}>{children}</Inner>
    </Link>
  );
}

export type ButtonAnchorProps = CommonProps & AnchorHTMLAttributes<HTMLAnchorElement>;

/** An external link styled as a button ("APKMirror ↗"). */
export function ButtonAnchor({ variant, size, icon, iconEnd, strong, block, className, children, ...rest }: ButtonAnchorProps) {
  return (
    <a className={classes({ variant, size, strong, block }, className)} {...rest}>
      <Inner icon={icon} iconEnd={iconEnd}>{children}</Inner>
    </a>
  );
}

/** Square, bare (no fill until hovered), at the control heights: `xs` (inside table rows), `sm`, `md` (default), `lg`. */
export type IconButtonSize = 'xs' | 'sm' | 'md' | 'lg';

export interface IconButtonProps extends Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'aria-label'> {
  /** Accessible name; required because the button has no visible text. */
  label: string;
  size?: IconButtonSize;
  /** @deprecated Icon buttons are ghost buttons now; `tone` changes nothing. Kept so existing callers compile. */
  tone?: 'default' | 'strong';
  /** A tonal fill at rest, like a secondary button: for one that stands alone beside text buttons (a toolbar). */
  filled?: boolean;
  /** Waiting on what it started: ignores clicks while keeping focus and spinning any sync icon smoothly. */
  pending?: boolean;
  children: ReactNode;
}

/** Square icon-only button. Pass the icon as children. */
export const IconButton = forwardRef<HTMLButtonElement, IconButtonProps>(function IconButton(
  { label, size = 'md', filled, pending, className, type = 'button', onClick, children, ...props },
  ref,
) {
  // `tone` is deprecated and does nothing; taken out here so it never reaches the DOM.
  const { tone: _deprecated, ...rest } = props;
  return (
    <button
      ref={ref}
      type={type}
      aria-label={label}
      aria-disabled={pending || undefined}
      className={cx('v2-iconbtn', `v2-iconbtn--${size}`, filled && 'v2-iconbtn--filled', pending && 'is-pending', className)}
      onClick={pending ? (e: MouseEvent<HTMLButtonElement>) => e.preventDefault() : onClick}
      {...rest}
    >
      {children}
    </button>
  );
});

export interface LinkButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  /**
   * `strong` and `quiet`: a quiet text action in a card header or under a list (secondary ink, 500, underlined on
   * hover: "See all", "View all", "Show details"); `inline` takes the surrounding text's font and colour and stays
   * underlined (a sentence's "try again").
   */
  tone?: 'strong' | 'quiet' | 'inline';
}

/** An in-page action that reads as an underlined link (a button: it does something, it does not go anywhere). */
export const LinkButton = forwardRef<HTMLButtonElement, LinkButtonProps>(function LinkButton(
  { tone = 'strong', className, type = 'button', ...rest },
  ref,
) {
  return <button ref={ref} type={type} className={cx('v2-linkbtn', `v2-linkbtn--${tone}`, className)} {...rest} />;
});
