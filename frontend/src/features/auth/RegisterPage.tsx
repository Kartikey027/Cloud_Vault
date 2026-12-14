import { useState, type FormEvent } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router';
import { useDocumentTitle } from '../../app/useDocumentTitle';
import { ApiError, asApiError } from '../../api/problem';
import { Alert } from '../../components/Alert';
import { Button } from '../../components/Button';
import { TextField } from '../../components/TextField';
import { useAuth } from './authContext';
import { hasFieldErrors, serverFieldErrors, type FieldErrors } from './formErrors';
import { safeRedirect } from './redirect';
import {
  PASSWORD_MIN_LENGTH,
  validateDisplayName,
  validateEmail,
  validateNewPassword,
} from './validation';

const FIELDS = ['email', 'displayName', 'password'] as const;
type Field = (typeof FIELDS)[number];

export function RegisterPage() {
  useDocumentTitle('Create an account');
  const { register } = useAuth();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const destination = safeRedirect(searchParams.get('redirect'));

  const [email, setEmail] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [password, setPassword] = useState('');
  const [fieldErrors, setFieldErrors] = useState<FieldErrors<Field>>({});
  const [failure, setFailure] = useState<Error | null>(null);
  const [submitting, setSubmitting] = useState(false);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const errors: FieldErrors<Field> = {
      email: validateEmail(email),
      displayName: validateDisplayName(displayName),
      password: validateNewPassword(password),
    };
    setFieldErrors(errors);
    setFailure(null);
    if (hasFieldErrors(errors)) {
      return;
    }

    setSubmitting(true);
    try {
      await register({
        email: email.trim(),
        password,
        // An empty name is sent as absent, which the API stores as no name.
        displayName: displayName.trim() || undefined,
      });
      await navigate(destination, { replace: true });
    } catch (error) {
      const problem = asApiError(error);
      setFailure(problem);
      setFieldErrors(serverFieldErrors(problem, FIELDS));
      setSubmitting(false);
    }
  }

  return (
    <>
      <h1 className="auth__title">Create an account</h1>
      {failure && (
        <Alert tone="error" requestId={failure instanceof ApiError ? failure.requestId : null}>
          {failure.message}
        </Alert>
      )}
      <form className="form" onSubmit={handleSubmit} noValidate>
        <TextField
          label="Email"
          name="email"
          type="email"
          autoComplete="email"
          value={email}
          onChange={(event) => setEmail(event.target.value)}
          error={fieldErrors.email}
        />
        <TextField
          label="Name"
          name="displayName"
          type="text"
          autoComplete="name"
          value={displayName}
          onChange={(event) => setDisplayName(event.target.value)}
          error={fieldErrors.displayName}
          hint="Optional. Shown to people you share files with."
        />
        <TextField
          label="Password"
          name="password"
          type="password"
          autoComplete="new-password"
          value={password}
          onChange={(event) => setPassword(event.target.value)}
          error={fieldErrors.password}
          hint={`At least ${PASSWORD_MIN_LENGTH} characters.`}
        />
        <Button type="submit" loading={submitting}>
          Create account
        </Button>
      </form>
      <p className="auth__switch">
        Already have an account? <Link to="/sign-in">Sign in</Link>
      </p>
    </>
  );
}
