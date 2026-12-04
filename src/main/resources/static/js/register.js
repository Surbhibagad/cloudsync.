import { api } from './api.js';
import { alertBox, messageOf, setBusy } from './ui.js';
import { applyServerDetails, clearFieldErrors, focusFirstInvalid, setFieldError, wirePasswordToggle } from './forms.js';

const form = document.getElementById('register-form');
const name = document.getElementById('name');
const email = document.getElementById('email');
const password = document.getElementById('password');
const confirm = document.getElementById('confirm');
const submit = document.getElementById('submit');
const formError = document.getElementById('form-error');
const strength = document.getElementById('strength-fill');

wirePasswordToggle(document.getElementById('toggle-password'), password);

/** A simple length-based hint. The real rules (10 to 72 bytes) are enforced by the server as well. */
password.addEventListener('input', () => {
  const length = password.value.length;
  strength.style.width = Math.min(100, (length / 16) * 100) + '%';
  strength.className = 'strength-fill' + (length >= 16 ? ' is-good' : length >= 10 ? ' is-ok' : '');
});

const byteLength = (text) => new TextEncoder().encode(text).length;

form.addEventListener('submit', async (event) => {
  event.preventDefault();
  formError.replaceChildren();
  clearFieldErrors(form);

  if (!name.value.trim()) setFieldError(name, 'Enter your name.');
  if (!email.value.trim()) setFieldError(email, 'Enter your email address.');
  else if (!email.validity.valid) setFieldError(email, 'Enter a valid email address, like name@example.com.');
  if (password.value.length < 10) setFieldError(password, 'Use at least 10 characters.');
  else if (byteLength(password.value) > 72) setFieldError(password, 'Use at most 72 bytes. Shorten the password or use fewer special characters.');
  if (!confirm.value) setFieldError(confirm, 'Enter the password again.');
  else if (confirm.value !== password.value) setFieldError(confirm, 'The passwords do not match.');
  if (focusFirstInvalid(form)) return;

  setBusy(submit, true, 'Creating account');
  const credentials = [email.value.trim(), password.value];
  try {
    await api.register(name.value.trim(), ...credentials);
  } catch (e) {
    setBusy(submit, false);
    if (e.status === 409) {
      setFieldError(email, 'An account with this email already exists. Sign in instead.');
      email.focus();
    } else if (e.status === 400) {
      const rest = applyServerDetails(form, e.details);
      if (!focusFirstInvalid(form) || rest.length) formError.append(alertBox('error', 'Check your details and try again.', rest));
    } else {
      formError.append(alertBox('error', messageOf(e)));
    }
    return;
  }
  try {
    await api.login(...credentials);
    location.replace('index.html');
  } catch {
    location.replace('login.html?registered=1');   // the account exists; just sign in manually
  }
});
