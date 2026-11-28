import { api, $, setMessage } from './app.js';

// El código viaja en el fragmento (#codigo=…), que el navegador no envía al servidor ni en el Referer.
const fromHash = new URLSearchParams(location.hash.slice(1)).get('codigo');
if (fromHash) {
  $('#code').value = fromHash;
  history.replaceState(null, '', location.pathname);
}

$('#register-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const msg = $('#msg');
  const button = event.target.querySelector('button[type="submit"]');
  const body = { code: $('#code').value.trim(), name: $('#name').value.trim(), email: $('#email').value.trim(), password: $('#password').value };
  if (!body.code || !body.name || !body.email || !body.password) return setMessage(msg, 'Completa todos los campos.');
  if (body.password.length < 10) return setMessage(msg, 'La contraseña debe tener al menos 10 caracteres.');
  button.disabled = true;
  try {
    await api('/api/auth/register', { method: 'POST', body });
    location.href = '/cuenta.html';
  } catch (error) {
    setMessage(msg, error.message);
    button.disabled = false;
  }
});
