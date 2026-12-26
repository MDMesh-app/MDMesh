import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { Pagination } from './Pagination';
import { render } from '../test/render';

const buttons = () => screen.queryAllByRole('button').map((b) => b.textContent);

describe('Pagination', () => {
  it('has no Previous or Next when everything fits on one page', () => {
    render(<Pagination page={1} pageSize={10} total={10} onPageChange={() => {}} />);
    expect(screen.getByText(/Showing/).textContent).toBe('Showing 1–10 of 10');
    expect(buttons()).toEqual([]);
  });

  it('has Previous and Next with a second page', () => {
    render(<Pagination page={1} pageSize={10} total={11} onPageChange={() => {}} />);
    expect(buttons()).toEqual(['Previous', 'Next']);
  });

  it('keeps Previous on a page past the last, so there is a way back', () => {
    render(<Pagination page={2} pageSize={10} total={4} onPageChange={() => {}} />);
    expect(buttons()).toEqual(['Previous', 'Next']);
  });
});
