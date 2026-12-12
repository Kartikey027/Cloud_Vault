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
import { validateEmail } from './validation';

type Field = 'email' | 'password';

export function SignInPage() {
  useDocumentTitle('Sign in');
  const { signIn, expired } = useAuth();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const destination = safeRedirect(searchParams.get('redirect'));

  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [fieldErrors, setFieldErrors] = useState<FieldErrors<Field>>({});
  const [failure, setFailure] = useState<Error | null>(null);
  const [submitting, setSubmitting] = useState(false);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const errors: FieldErrors<Field> = {
      email: validateEmail(email),
      password: password ? undefined : 'Enter your password.',
    };
    setFieldErrors(errors);
    setFailure(null);
    if (hasFieldErrors(errors)) {
      return;
    }

    setSubmitting(true);
    try {
      await signIn({ email: email.trim(), password });
      await navigate(destination, { replace: true });
    } catch (error) {
      const problem = asApiError(error);
      setFailure(problem);
      setFieldErrors(serverFieldErrors(problem, ['email', 'password'] as const));
      setSubmitting(false);
    }
  }

  return (
    <>
      <h1 className="auth__title">Sign in</h1>
      {expired && (
        <Alert tone="info" title="Your session expired">
          Sign in again to continue.
        </Alert>
      )}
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
          label="Password"
          name="password"
          type="password"
          autoComplete="current-password"
          value={password}
          onChange={(event) => setPassword(event.target.value)}
          error={fieldErrors.password}
        />
        <Button type="submit" loading={submitting}>
          Sign in
        </Button>
      </form>
      <p className="auth__switch">
        New to CloudVault? <Link to="/register">Create an account</Link>
      </p>
    </>
  );
}
