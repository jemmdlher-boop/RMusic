import { api, $, setMessage } from './app.js';

// Solo se vuelve a rutas internas del propio sitio (evita redirecciones abiertas).
function safeReturn() {
  const target = new URLSearchParams(location.search).get('volver') || '/cuenta.html';
  return /^\/(?!\/)[\w\-./#%]*$/.test(target) ? target : '/cuenta.html';
}

$('#login-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const msg = $('#msg');
  const button = event.target.querySelector('button[type="submit"]');
  const email = $('#email').value.trim();
  const password = $('#password').value;
  if (!email || !password) return setMessage(msg, 'Escribe tu correo y tu contraseña.');
  button.disabled = true;
  setMessage(msg, '');
  try {
    const { role } = await api('/api/auth/login', { method: 'POST', body: { email, password } });
    const target = safeReturn();
    location.href = role === 'admin' && target === '/cuenta.html' ? '/admin.html' : decodeURIComponent(target);
  } catch (error) {
    setMessage(msg, error.message);
    button.disabled = false;
  }
});
