import { useEffect, useState } from 'react';
import { createServiceCustomer, deleteServiceCustomer, exportServiceCustomer, listServiceCustomers, resumeServiceCustomer, suspendServiceCustomer, updateServiceCustomerLimits, type CreateServiceCustomer, type ServiceCustomer, type ServiceCustomerLimits } from '../api/serviceCustomers';
import { Badge, Button, Callout, Card, EmptyState, Field, Grid, GridCell, Input, MetaGrid, Modal, PasswordInput, SkeletonRows, Textarea } from '../ui';
import { PageHeader } from '../ui/PageHeader';
import './ServiceCustomersPage.css';

type LifecycleAction = { customer: ServiceCustomer; operation: 'suspend' | 'resume' } | null;
const EMPTY_CREATE: CreateServiceCustomer = { name: '', description: '', email: '', administratorName: '', oldPassword: '' };

/** Superadmin-only Service Mode tenant administration. Deliberately no tenant impersonation affordance. */
export function ServiceCustomersPage() {
  const [customers, setCustomers] = useState<ServiceCustomer[]>([]);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [createOpen, setCreateOpen] = useState(false);
  const [create, setCreate] = useState<CreateServiceCustomer>(EMPTY_CREATE);
  const [createError, setCreateError] = useState('');
  const [credential, setCredential] = useState<string | null>(null);
  const [lifecycle, setLifecycle] = useState<LifecycleAction>(null);
  const [lifecyclePassword, setLifecyclePassword] = useState('');
  const [terminating, setTerminating] = useState<ServiceCustomer | null>(null);
  const [terminationPassword, setTerminationPassword] = useState('');
  const [planCustomer, setPlanCustomer] = useState<ServiceCustomer | null>(null);
  const [plan, setPlan] = useState<ServiceCustomerLimits>({ deviceLimit: 0, userLimit: 0, applicationLimit: 0, sizeLimit: 0, oldPassword: '' });
  const load = () => { setLoading(true); setError(''); void listServiceCustomers().then(setCustomers).catch((e: Error) => setError(e.message)).finally(() => setLoading(false)); };
  useEffect(load, []);
  const openCreate = () => { setCreateError(''); setCreateOpen(true); };
  const closeCreate = () => { if (!busy) { setCreateOpen(false); setCreate(EMPTY_CREATE); setCreateError(''); } };
  const submitCreate = async () => {
    if (busy || !create.name.trim() || !create.email.trim() || !create.administratorName.trim() || !create.oldPassword) return;
    setBusy(true); setCreateError('');
    try { setCredential(await createServiceCustomer({ ...create, name: create.name.trim(), email: create.email.trim(), administratorName: create.administratorName.trim() })); setCreateOpen(false); setCreate(EMPTY_CREATE); load(); }
    catch (e) { setCreateError((e as Error).message); } finally { setBusy(false); }
  };
  const closeLifecycle = () => { if (!busy) { setLifecycle(null); setLifecyclePassword(''); } };
  const submitLifecycle = async () => {
    if (!lifecycle || busy || !lifecyclePassword) return;
    setBusy(true); setError('');
    try { if (lifecycle.operation === 'suspend') await suspendServiceCustomer(lifecycle.customer.id, lifecyclePassword); else await resumeServiceCustomer(lifecycle.customer.id, lifecyclePassword); setLifecycle(null); setLifecyclePassword(''); load(); }
    catch (e) { setError((e as Error).message); } finally { setBusy(false); }
  };
  const exportTenant = async (customer: ServiceCustomer) => {
    setError('');
    try { const json = JSON.stringify(await exportServiceCustomer(customer.id), null, 2); const url = URL.createObjectURL(new Blob([json], { type: 'application/json' })); const link = document.createElement('a'); link.href = url; link.download = `${customer.name.replace(/[^a-z0-9]+/gi, '-').replace(/(^-|-$)/g, '') || 'customer'}-export.json`; link.click(); URL.revokeObjectURL(url); }
    catch (e) { setError((e as Error).message); }
  };
  const closeTermination = () => { if (!busy) { setTerminating(null); setTerminationPassword(''); } };
  const submitTermination = async () => {
    if (!terminating || busy || !terminationPassword) return;
    setBusy(true); setError('');
    try { await deleteServiceCustomer(terminating.id, terminationPassword, true); setTerminating(null); setTerminationPassword(''); load(); }
    catch (e) { setError((e as Error).message); } finally { setBusy(false); }
  };
  const openPlan = (customer: ServiceCustomer) => { setPlanCustomer(customer); setPlan({ deviceLimit: customer.deviceLimit, userLimit: customer.userLimit, applicationLimit: customer.applicationLimit, sizeLimit: customer.sizeLimit, oldPassword: '' }); };
  const submitPlan = async () => {
    if (!planCustomer || busy || !plan.oldPassword) return;
    setBusy(true); setError('');
    try { await updateServiceCustomerLimits(planCustomer.id, plan); setPlanCustomer(null); setPlan({ ...plan, oldPassword: '' }); load(); }
    catch (e) { setError((e as Error).message); } finally { setBusy(false); }
  };
  return <>
    <PageHeader title="Customers" subtitle="Isolated Shared-install tenants. Customer administrators manage their own users, devices, configurations, and data." subtitleMaxCh={72} actions={<Button variant="primary" size="lg" onClick={openCreate}>Create customer</Button>} />
    {error ? <Callout tone="alert" role="alert">{error}</Callout> : null}
    {loading ? <Card padding="none" clip aria-busy="true"><SkeletonRows count={3} label="Loading customers…" /></Card> : null}
    {!loading && customers.length === 0 ? <Card><EmptyState title="No customers yet" action={<Button variant="primary" onClick={openCreate}>Create customer</Button>}>Create an isolated customer tenant when they are ready to manage devices.</EmptyState></Card> : null}
    {!loading && customers.length > 0 ? <Grid as="ul" stretch aria-label="Customers" className="v2-service-customers__grid">{customers.map((customer) => <GridCell as="li" span={4} key={customer.id}><CustomerCard customer={customer} onPlan={() => openPlan(customer)} onLifecycle={() => setLifecycle({ customer, operation: customer.serviceStatus === 'suspended' ? 'resume' : 'suspend' })} onExport={() => void exportTenant(customer)} onTerminate={() => setTerminating(customer)} /></GridCell>)}</Grid> : null}
    <Modal open={createOpen} onClose={closeCreate} title="Create customer" description="Creates an isolated tenant administrator, initial configuration, and empty device group." dismissOnBackdrop={false} footer={<><Button size="lg" disabled={busy} onClick={closeCreate}>Cancel</Button><Button size="lg" disabled={busy || !create.name.trim() || !create.email.trim() || !create.administratorName.trim() || !create.oldPassword} onClick={() => void submitCreate()}>{busy ? 'Creating…' : 'Create customer'}</Button></>}>
      {createError ? <Callout tone="alert" role="alert">{createError}</Callout> : null}
      <Field label="Customer name"><Input value={create.name} autoComplete="organization" onChange={(e) => setCreate({ ...create, name: e.target.value })} /></Field><Field label="Administrator name"><Input value={create.administratorName} autoComplete="name" onChange={(e) => setCreate({ ...create, administratorName: e.target.value })} /></Field><Field label="Administrator email"><Input type="email" value={create.email} autoComplete="email" onChange={(e) => setCreate({ ...create, email: e.target.value })} /></Field><Field label="Description" help="Optional internal note."><Textarea value={create.description ?? ''} onChange={(e) => setCreate({ ...create, description: e.target.value })} /></Field><Field label="Your current password" help="Required before a tenant can be created."><PasswordInput value={create.oldPassword} autoComplete="current-password" onChange={(e) => setCreate({ ...create, oldPassword: e.target.value })} /></Field>
    </Modal>
    <Modal open={credential !== null} onClose={() => setCredential(null)} title="Save the initial credential" description="Give this credential to the customer securely. They must set a new password at their first sign-in; it will not be shown again." dismissOnBackdrop={false} footer={<Button size="lg" onClick={() => setCredential(null)}>I saved it</Button>}><Field label="Generated login and temporary password"><Input readOnly value={credential ?? ''} onFocus={(e) => e.currentTarget.select()} /></Field></Modal>
    <Modal open={lifecycle !== null} onClose={closeLifecycle} title={`${lifecycle?.operation === 'suspend' ? 'Suspend' : 'Resume'} ${lifecycle?.customer.name ?? ''}?`} description={lifecycle?.operation === 'suspend' ? 'Suspended tenant administrators cannot sign in. Existing enrolled devices retain their last configuration.' : 'Restores the tenant administrator’s ability to sign in.'} dismissOnBackdrop={false} footer={<><Button size="lg" disabled={busy} onClick={closeLifecycle}>Cancel</Button><Button size="lg" disabled={busy || !lifecyclePassword} onClick={() => void submitLifecycle()}>{busy ? 'Saving…' : lifecycle?.operation === 'suspend' ? 'Suspend customer' : 'Resume customer'}</Button></>}><Field label="Your current password"><PasswordInput value={lifecyclePassword} autoComplete="current-password" onChange={(e) => setLifecyclePassword(e.target.value)} /></Field></Modal>
    <Modal open={terminating !== null} role="alertdialog" onClose={closeTermination} title={`Terminate ${terminating?.name ?? ''}?`} description="This permanently removes the tenant, its users, configurations, groups, and enrolled device records. Export first if you need a record." dismissOnBackdrop={false} footer={<><Button size="lg" disabled={busy} onClick={closeTermination}>Cancel</Button><Button size="lg" variant="danger-primary" disabled={busy || !terminationPassword} onClick={() => void submitTermination()}>{busy ? 'Terminating…' : 'Terminate customer'}</Button></>}><Field label="Your current password" help="Required to confirm this irreversible lifecycle operation."><PasswordInput value={terminationPassword} autoComplete="current-password" onChange={(e) => setTerminationPassword(e.target.value)} /></Field></Modal>
    <Modal open={planCustomer !== null} onClose={() => !busy && setPlanCustomer(null)} title={`Plan limits: ${planCustomer?.name ?? ''}`} description="Zero means unlimited. Limits are enforced by the server; customers can see their usage but cannot change this plan." dismissOnBackdrop={false} footer={<><Button size="lg" disabled={busy} onClick={() => setPlanCustomer(null)}>Cancel</Button><Button size="lg" disabled={busy || !plan.oldPassword} onClick={() => void submitPlan()}>{busy ? 'Saving…' : 'Save limits'}</Button></>}><Field label="Devices"><Input type="number" min="0" value={plan.deviceLimit} onChange={(e) => setPlan({ ...plan, deviceLimit: Number(e.target.value) })} /></Field><Field label="Users"><Input type="number" min="0" value={plan.userLimit} onChange={(e) => setPlan({ ...plan, userLimit: Number(e.target.value) })} /></Field><Field label="Personal apps"><Input type="number" min="0" value={plan.applicationLimit} onChange={(e) => setPlan({ ...plan, applicationLimit: Number(e.target.value) })} /></Field><Field label="Storage (MiB)"><Input type="number" min="0" value={plan.sizeLimit} onChange={(e) => setPlan({ ...plan, sizeLimit: Number(e.target.value) })} /></Field><Field label="Your current password"><PasswordInput value={plan.oldPassword} autoComplete="current-password" onChange={(e) => setPlan({ ...plan, oldPassword: e.target.value })} /></Field></Modal>
  </>;
}

function CustomerCard({ customer, onPlan, onLifecycle, onExport, onTerminate }: { customer: ServiceCustomer; onPlan: () => void; onLifecycle: () => void; onExport: () => void; onTerminate: () => void }) {
  const suspended = customer.serviceStatus === 'suspended';
  const limit = (value: number) => value > 0 ? value : 'Unlimited';
  return <Card as="article" aria-label={customer.name} className="v2-service-customer-card"><div className="v2-service-customer-card__top"><div><div className="v2-service-customer-card__line"><strong>{customer.name}</strong><Badge tone={suspended ? 'warn' : 'ok'}>{suspended ? 'Suspended' : 'Active'}</Badge></div>{customer.description ? <span className="v2-service-customer-card__desc">{customer.description}</span> : null}</div></div><MetaGrid boxed columns="repeat(2, minmax(0, 1fr))" cells={[{ key: 'users', label: 'Users', value: `${customer.userCount} / ${limit(customer.userLimit)}` }, { key: 'devices', label: 'Devices', value: `${customer.deviceCount} / ${limit(customer.deviceLimit)}` }, { key: 'apps', label: 'Personal apps', value: limit(customer.applicationLimit) }, { key: 'storage', label: 'Storage', value: customer.sizeLimit > 0 ? `${customer.sizeLimit} MiB` : 'Unlimited' }]} /><div className="v2-service-customer-card__admin"><span>Administrator</span><strong>{customer.email || '—'}</strong></div><div className="v2-service-customer-card__foot"><Button size="sm" onClick={onPlan}>Plan</Button><Button size="sm" onClick={onLifecycle}>{suspended ? 'Resume' : 'Suspend'}</Button><Button size="sm" variant="ghost" onClick={onExport}>Export</Button><Button size="sm" variant="danger" onClick={onTerminate}>Terminate</Button></div></Card>;
}
