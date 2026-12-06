import { describe, expect, it } from 'vitest';
import { quotaErrorText } from './appsModel';

describe('quotaErrorText', () => {
  const intl = createIntl({ locale: 'en' });
  it('turns service quota response keys into actionable console wording', () => {
    expect(quotaErrorText(new Error('error.service.quota.applications.exceeded'), intl)).toContain('personal app limit');
    expect(quotaErrorText(new Error('error.service.quota.users.exceeded'), intl)).toContain('user limit');
    expect(quotaErrorText(new Error('error.size.limit.exceeded'), intl)).toContain('storage limit');
  });

  it('leaves unrelated failures to the regular error path', () => {
    expect(quotaErrorText(new Error('error.file.save'), intl)).toBeNull();
  });
});
import { createIntl } from 'react-intl';
