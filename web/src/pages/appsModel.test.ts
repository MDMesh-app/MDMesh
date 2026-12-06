import { describe, expect, it } from 'vitest';
import { quotaErrorText } from './appsModel';

describe('quotaErrorText', () => {
  it('turns service quota response keys into actionable console wording', () => {
    expect(quotaErrorText(new Error('error.service.quota.applications.exceeded'))).toContain('personal app limit');
    expect(quotaErrorText(new Error('error.service.quota.users.exceeded'))).toContain('user limit');
    expect(quotaErrorText(new Error('error.size.limit.exceeded'))).toContain('storage limit');
  });

  it('leaves unrelated failures to the regular error path', () => {
    expect(quotaErrorText(new Error('error.file.save'))).toBeNull();
  });
});
