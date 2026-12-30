import type { ReactNode } from 'react';
import { Badge, type BadgeTone } from '../../ui';
import { cx } from '../../ui/cx';
import './ConfigBandHeader.css';

export interface ConfigBandHeaderProps {
  /** Optional anchor id targeted by nested SectionNav sub-anchors. */
  id?: string;
  /** Sub-section heading text, rendered as an h3 inside the section card. */
  title: ReactNode;
  /** Quiet one-line context shown beside the title. */
  description?: ReactNode;
  /** Capability/API badges shown next to the title. */
  tags?: ReactNode;
  /** Right-aligned status/count pill (e.g. "2 enforced", "3 set"). */
  meta?: ReactNode;
  metaTone?: BadgeTone;
  /** Whether the band sits directly beneath the card header (drops the top hairline). */
  first?: boolean;
  className?: string;
}

/**
 * Recessed sub-section band header inside a configuration editor card.
 * Replaces bare uppercase eyebrows with a crisp hairline-bounded band and optional live count pill.
 */
export function ConfigBandHeader({
  id,
  title,
  description,
  tags,
  meta,
  metaTone = 'neutral',
  first,
  className,
}: ConfigBandHeaderProps) {
  return (
    <div id={id} className={cx('v2-cfged-band', first && 'v2-cfged-band--first', className)}>
      <div className="v2-cfged-band__lead">
        <h3 className="v2-cfged-band__title">{title}</h3>
        {tags ? <span className="v2-cfged-band__tags">{tags}</span> : null}
        {description ? <span className="v2-cfged-band__desc">{description}</span> : null}
      </div>
      {meta !== undefined && meta !== null && meta !== '' ? (
        <Badge tone={metaTone} size="xs" className="v2-cfged-band__meta v2-num">
          {meta}
        </Badge>
      ) : null}
    </div>
  );
}
