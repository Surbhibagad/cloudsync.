// Accessible form helpers: an error is connected to its input with aria-describedby (set in the HTML),
// the input is marked aria-invalid, and the first invalid field receives focus.

export function setFieldError(input, message) {
  const error = document.getElementById(input.id + '-error');
  if (message) {
    input.setAttribute('aria-invalid', 'true');
    if (error) { error.textContent = message; error.hidden = false; }
  } else {
    input.removeAttribute('aria-invalid');
    if (error) { error.textContent = ''; error.hidden = true; }
  }
}

export function clearFieldErrors(form) {
  form.querySelectorAll('.input').forEach((input) => setFieldError(input, null));
}

/** Focuses the first field marked invalid so keyboard and screen-reader users land on the problem. */
export function focusFirstInvalid(form) {
  const first = form.querySelector('[aria-invalid="true"]');
  if (first) first.focus();
  return Boolean(first);
}

/** Wires a "Show / Hide" button to a password input. */
export function wirePasswordToggle(button, input) {
  button.addEventListener('click', () => {
    const show = input.type === 'password';
    input.type = show ? 'text' : 'password';
    button.textContent = show ? 'Hide' : 'Show';
    button.setAttribute('aria-pressed', String(show));
  });
}

/**
 * The server reports validation problems as strings such as "email: must be a valid email address".
 * Those that name one of our fields are shown at that field; the rest are returned for a general message.
 */
export function applyServerDetails(form, details = []) {
  const rest = [];
  for (const detail of details) {
    const m = /^(\w+):\s*(.+)$/.exec(detail);
    const input = m && form.elements[m[1]];
    if (input && input.id) setFieldError(input, m[2].charAt(0).toUpperCase() + m[2].slice(1) + '.');
    else rest.push(detail);
  }
  return rest;
}
