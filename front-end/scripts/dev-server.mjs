import { createServer } from 'vite';
import { existsSync } from 'node:fs';

const port = Number(process.env.FRONTEND_PORT || 5173);
if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid FRONTEND_PORT');
const server = await createServer({ server: { host: '127.0.0.1', port, strictPort: true, open: false } });
await server.listen();
console.log(JSON.stringify({ service: 'frontend', port, pid: process.pid, ready: true }));

let closing = false;
const stop = async () => {
  if (closing) return;
  closing = true;
  clearInterval(watch);
  const deadline = setTimeout(() => process.exit(1), 10_000);
  try { await server.close(); } finally { clearTimeout(deadline); }
};
const watch = setInterval(() => {
  if (process.env.CODINGSTAR_FRONTEND_STOP_FILE && existsSync(process.env.CODINGSTAR_FRONTEND_STOP_FILE)) void stop();
}, 250);
watch.unref();
process.on('SIGINT', stop);
process.on('SIGTERM', stop);
