import { api } from './api.js';
import { alertBox, messageOf, safeNext, setBusy } from './ui.js';
import { clearFieldErrors, focusFirstInvalid, setFieldError, wirePasswordToggle } from './forms.js';

const params = new URLSearchParams(location.search);
const next = safeNext(params.get('next'));
const form = document.getElementById('login-form');
const email = document.getElementById('email');
const password = document.getElementById('password');
const submit = document.getElementById('submit');
const formError = document.getElementById('form-error');
const notice = document.getElementById('notice');

wirePasswordToggle(document.getElementById('toggle-password'), password);

if (params.get('expired')) notice.append(alertBox('info', 'Your session ended. Sign in again to continue.'));
else if (params.get('registered')) notice.append(alertBox('ok', 'Account created. Sign in to get started.'));

// Already signed in? Skip the form. A 401 here is normal and must not redirect, hence me(false).
api.me(false).then(() => location.replace(next)).catch(() => { /* not signed in: stay on this page */ });

form.addEventListener('submit', async (event) => {
  event.preventDefault();
  formError.replaceChildren();
  clearFieldErrors(form);

  if (!email.value.trim()) setFieldError(email, 'Enter your email address.');
  else if (!email.validity.valid) setFieldError(email, 'Enter a valid email address, like name@example.com.');
  if (!password.value) setFieldError(password, 'Enter your password.');
  if (focusFirstInvalid(form)) return;

  setBusy(submit, true, 'Signing in');
  try {
    await api.login(email.value.trim(), password.value);   // the server sets the HttpOnly cookie; nothing is kept here
    location.replace(next);
  } catch (e) {
    setBusy(submit, false);
    if (e.status === 401) formError.append(alertBox('error', 'The email or password is incorrect.'));
    else if (e.status === 400) formError.append(alertBox('error', 'Check your details and try again.', e.details));
    else formError.append(alertBox('error', messageOf(e)));
    password.value = '';
    password.focus();
  }
});
