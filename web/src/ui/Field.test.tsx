import { useState } from 'react';
import { fireEvent, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { Field } from './Field';
import { Input, Select, Textarea } from './Input';
import { PasswordInput } from './Password';
import { render } from '../test/render';
import { chooseOption } from '../test/select';

/** The control's accessible description: its help and error, by id. */
const described = (el: HTMLElement) =>
  (el.getAttribute('aria-describedby') ?? '')
    .split(' ')
    .filter(Boolean)
    .map((id) => document.getElementById(id)?.textContent ?? '')
    .join(' ');

function Form({ onSave }: { onSave: () => void }) {
  const [email, setEmail] = useState('');
  const [role, setRole] = useState('');
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        onSave();
      }}
    >
      <Field label="Email" help="Recovery links go here.">
        <Input type="email" value={email} onChange={(e) => setEmail(e.target.value)} />
      </Field>
      <Field label="Login">
        <Input required defaultValue="op" />
      </Field>
      <Field label="Password">
        <PasswordInput required />
      </Field>
      <Field label="Notes">
        <Textarea required />
      </Field>
      <Field label="Role">
        <Select value={role} required onChange={(e) => setRole(e.target.value)}>
          <option value="" disabled>
            Select a role
          </option>
          <option value="7">Operators</option>
        </Select>
      </Field>
      <button type="submit">Save</button>
    </form>
  );
}

describe('Field: a control the browser refuses on submit', () => {
  it('shows as an error, with the browser’s message tied to it, until its value is valid', () => {
    const onSave = vi.fn();
    render(<Form onSave={onSave} />);
    const email = screen.getByLabelText('Email');
    const password = screen.getByLabelText('Password');
    const notes = screen.getByLabelText('Notes');
    const login = screen.getByLabelText('Login');
    fireEvent.change(email, { target: { value: 'not-an-email' } });
    // Nothing is marked before a submit, however the value stands.
    expect(email.getAttribute('aria-invalid')).toBeNull();
    expect(described(email)).toBe('Recovery links go here.');

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(onSave).not.toHaveBeenCalled();
    for (const el of [email, password, notes]) {
      expect(el.getAttribute('aria-invalid')).toBe('true');
      expect(el.classList.contains('is-invalid')).toBe(true);
      expect(described(el)).toContain((el as HTMLInputElement).validationMessage);
    }
    expect((email as HTMLInputElement).validationMessage).not.toBe('');
    // A valid control stays as it was.
    expect(login.getAttribute('aria-invalid')).toBeNull();

    // Each clears as its value becomes valid; a value still wrong keeps the error.
    fireEvent.change(email, { target: { value: 'still wrong' } });
    expect(email.getAttribute('aria-invalid')).toBe('true');
    fireEvent.change(email, { target: { value: 'ops@acme.example' } });
    expect(email.getAttribute('aria-invalid')).toBeNull();
    expect(email.classList.contains('is-invalid')).toBe(false);
    expect(described(email)).toBe('Recovery links go here.');
    fireEvent.change(password, { target: { value: 'secret' } });
    expect(password.getAttribute('aria-invalid')).toBeNull();
    expect(notes.getAttribute('aria-invalid')).toBe('true');
  });

  it('marks a required Select with nothing chosen, on its button, and clears it once one is picked', () => {
    render(<Form onSave={() => {}} />);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    const role = screen.getByRole('combobox', { name: 'Role' });
    expect(role.getAttribute('aria-invalid')).toBe('true');
    expect(described(role)).not.toBe('');
    chooseOption(role, { value: '7' });
    expect(role.getAttribute('aria-invalid')).toBeNull();
    expect(role.getAttribute('aria-describedby')).toBeNull();
  });

  it('clears once the control stops being required, with no edit to the control', () => {
    // As the user editor's confirmation box: required only while a new password is typed elsewhere.
    function Optional() {
      const [needed, setNeeded] = useState(true);
      return (
        <form onSubmit={(e) => e.preventDefault()}>
          <label>
            <input type="checkbox" checked={needed} onChange={(e) => setNeeded(e.target.checked)} />
            Change password
          </label>
          <Field label="Confirm password">
            <PasswordInput required={needed} />
          </Field>
          <button type="submit">Save</button>
        </form>
      );
    }
    render(<Optional />);
    const confirm = screen.getByLabelText('Confirm password');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(confirm.getAttribute('aria-invalid')).toBe('true');
    fireEvent.click(screen.getByRole('checkbox', { name: 'Change password' }));
    expect(confirm.getAttribute('aria-invalid')).toBeNull();
    expect(confirm.getAttribute('aria-describedby')).toBeNull();
  });

  it('keeps the refused control’s message while another control in the same field is edited', () => {
    render(
      <form onSubmit={(e) => e.preventDefault()}>
        <Field label="Port">
          <Input required />
          <input aria-label="Note" />
        </Field>
        <button type="submit">Save</button>
      </form>,
    );
    const port = screen.getByLabelText('Port');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(port.getAttribute('aria-invalid')).toBe('true');
    fireEvent.change(screen.getByLabelText('Note'), { target: { value: 'x' } });
    expect(port.getAttribute('aria-invalid')).toBe('true');
    fireEvent.change(port, { target: { value: '8080' } });
    expect(port.getAttribute('aria-invalid')).toBeNull();
  });

  it('lets an explicit error win over the browser’s message', () => {
    render(
      <form>
        <Field label="Email" error="That email address is already in use.">
          <Input type="email" defaultValue="nope" />
        </Field>
        <button type="submit">Save</button>
      </form>,
    );
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(described(screen.getByLabelText('Email'))).toBe('That email address is already in use.');
  });
});
