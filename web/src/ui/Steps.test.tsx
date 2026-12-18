// Steps carry no numbered circles: a card header and the stepper say "Step n of m" over the title, rollout stages
// lead with an icon tile, and numbered instructions keep a quiet numeral, or "1." on rows for the Overview's
// first-run list.
import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { CardHeader } from './Card';
import { IconUsers } from './icons';
import { NumberedSteps, RolloutSteps, Stepper } from './Steps';
import { render } from '../test/render';

describe('CardHeader number', () => {
  it('reads "Step 2 of 2" above the title, with no circle', () => {
    const { container } = render(<CardHeader number={2} of={2} title="Enroll the device" />);
    const heading = screen.getByRole('heading', { name: 'Enroll the device' });
    const eyebrow = screen.getByText('Step 2 of 2');
    expect(eyebrow.compareDocumentPosition(heading) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(container.querySelector('.v2-stepmark')).toBeNull();
  });

  it('leaves a header without a number as it was', () => {
    render(<CardHeader title="Connection" />);
    expect(screen.queryByText(/^Step/)).toBeNull();
  });
});

describe('Stepper', () => {
  const steps = ['File', 'Check details', 'Add'];

  it('names the current step under "Step 2 of 3"', () => {
    render(<Stepper steps={steps} current={1} aria-label="Progress" />);
    const group = screen.getByRole('group', { name: 'Progress' });
    expect(group.textContent).toBe('Step 2 of 3Check details');
    expect(group.querySelector('[aria-current="step"]')?.textContent).toBe('Check details');
    expect(group.querySelector('.v2-stepmark')).toBeNull();
  });

  it('says Done, with no current step, once every step is', () => {
    render(<Stepper steps={steps} current={3} />);
    const group = screen.getByRole('group', { name: 'Progress' });
    expect(group.textContent).toBe('Step 3 of 3Done');
    expect(group.querySelector('[aria-current]')).toBeNull();
  });
});

describe('RolloutSteps', () => {
  it('leads each stage with its icon tile, not a number', () => {
    const { container } = render(
      <RolloutSteps
        steps={[
          { key: 'fleet', step: 'Step 2', name: 'Everyone else', icon: <IconUsers />, state: 'Waiting', done: 0, total: null },
        ]}
      />,
    );
    const head = container.querySelector('.v2-rollout__head');
    expect(head?.querySelector('.v2-icontile svg')).not.toBeNull();
    expect(head?.querySelector('.v2-stepmark')).toBeNull();
    expect(head?.textContent).toBe('Step 2: Everyone elseWaiting');
  });
});

describe('NumberedSteps', () => {
  it('numbers each line with a quiet numeral', () => {
    const { container } = render(<NumberedSteps steps={['Reset the device.', 'Scan the code.']} />);
    expect([...container.querySelectorAll('.v2-numsteps__n')].map((n) => n.textContent)).toEqual(['1', '2']);
    expect(container.querySelector('.v2-stepmark')).toBeNull();
  });

  it('sets "1." in the line\'s own type, a row per step, when asked (the Overview first-run list)', () => {
    const { container } = render(<NumberedSteps mark="rows" steps={['Pick a configuration.', 'Make a code.']} />);
    expect(container.querySelector('ol')?.classList.contains('v2-numsteps--rows')).toBe(true);
    expect([...container.querySelectorAll('.v2-numsteps__n')].map((n) => n.textContent)).toEqual(['1.', '2.']);
  });
});
