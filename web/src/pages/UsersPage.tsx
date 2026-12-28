// Users & roles (/users): console accounts and their roles. Who reaches it follows `settings` (ext/core/access.ts);
// whether this account administers users is the server's call (a super-admin or an org admin), asked here.
import { useEffect, useState, type ReactNode } from 'react';
import { useIntl } from 'react-intl';
import { useAuth } from '../auth/AuthContext';
import type { AuthUser } from '../api/auth';
import { getManagementCapabilities, managementError, type ManagementCapabilities } from '../api/users';
import { getSwr, setSwr } from '../data/swrCache';
import { Card } from '../ui/Card';
import { EmptyState } from '../ui/EmptyState';
import { ErrorState } from '../ui/ErrorState';
import { IconLock } from '../ui/icons';
import { PageHeader } from '../ui/PageHeader';
import { SkeletonRows } from '../ui/Skeleton';
import { usersMessages as m } from './users/messages';
import { NewButton, UsersSection } from './users/UsersSection';

type Answer = { user: AuthUser; capabilities: ManagementCapabilities | null; error: string };

export function UsersPage() {
  const intl = useIntl();
  const { user } = useAuth();
  const capKey = user ? `users:caps:${user.id ?? user.login}` : '';
  const [answer, setAnswer] = useState<Answer | null>(() => {
    if (!user) return null;
    const warm = getSwr<ManagementCapabilities>(capKey);
    return warm ? { user, capabilities: warm, error: '' } : null;
  });
  const [retry, setRetry] = useState(0);
  useEffect(() => {
    if (!user) return;
    const controller = new AbortController();
    getManagementCapabilities(controller.signal).then(
      (capabilities) => {
        if (!controller.signal.aborted) {
          setSwr(capKey, capabilities);
          setAnswer({ user, capabilities, error: '' });
        }
      },
      (error) => {
        if (!controller.signal.aborted) setAnswer({ user, capabilities: null, error: managementError(error) });
      },
    );
    return () => controller.abort();
  }, [user, retry, capKey]);
  // An answer for an earlier sign-in is no answer.
  const current = answer?.user === user ? answer : null;

  const header = (actions?: ReactNode) => (
    <PageHeader title={intl.formatMessage(m.title)} subtitle={intl.formatMessage(m.subtitle)} actions={actions} />
  );
  // The section draws the header itself, with its New button as the page's primary.
  if (current?.capabilities?.users) return <UsersSection capabilities={current.capabilities} header={header} />;

  let body;
  if (current?.error) {
    body = (
      <Card>
        <ErrorState
          thing={intl.formatMessage(m.failed)}
          detail={current.error}
          onRetry={() => {
            setAnswer(null);
            setRetry((r) => r + 1);
          }}
        />
      </Card>
    );
  } else if (current) {
    body = (
      <Card>
        <EmptyState icon={<IconLock size={18} />} title={intl.formatMessage(m.notAdmin)}>
          {intl.formatMessage(m.notAdminBody)}
        </EmptyState>
      </Card>
    );
  } else {
    body = (
      <Card>
        <SkeletonRows count={3} label={intl.formatMessage(m.loading)} />
      </Card>
    );
  }

  return (
    <>
      {/* Still asking: the section's New user, disabled, so the header keeps its height when the section arrives. */}
      {header(current ? undefined : <NewButton />)}
      {body}
    </>
  );
}
