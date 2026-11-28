// Crea (o restablece) una cuenta de administrador. Pide los datos por consola; nada queda en el código.
//   npm run create-admin
import readline from 'node:readline/promises';
import { stdin, stdout } from 'node:process';
import { one, run } from '../server/db.js';
import { hashPassword, passwordProblem } from '../server/security.js';

const rl = readline.createInterface({ input: stdin, output: stdout });
const email = (process.env.ADMIN_EMAIL || await rl.question('Correo del administrador: ')).trim().toLowerCase();
const name = (process.env.ADMIN_NAME || await rl.question('Nombre visible: ')).trim() || 'Administrador';
let password = process.env.ADMIN_PASSWORD;
if (!password) {
  // Oculta lo que se escribe en la terminal.
  rl._writeToOutput = (s) => { if (!rl.stdoutMuted) stdout.write(s); };
  stdout.write('Contraseña (mín. 10 caracteres): ');
  rl.stdoutMuted = true;
  password = await rl.question('');
  rl.stdoutMuted = false;
  stdout.write('\n');
}
rl.close();
const problem = passwordProblem(password);
if (problem) { console.error(problem); process.exit(1); }
const hash = await hashPassword(password);
if (one('SELECT id FROM users WHERE email = ?', email)) {
  run("UPDATE users SET password_hash = ?, role = 'admin', active = 1 WHERE email = ?", hash, email);
  run('DELETE FROM sessions WHERE user_id = (SELECT id FROM users WHERE email = ?)', email);
  console.log(`Administrador actualizado: ${email}`);
} else {
  run("INSERT INTO users(email, name, password_hash, role) VALUES(?, ?, ?, 'admin')", email, name, hash);
  console.log(`Administrador creado: ${email}`);
}
process.exit(0);
