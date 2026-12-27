import { pathToFileURL } from 'node:url';
import { parseArgs } from 'node:util';

const healthUrl = 'http://127.0.0.1:3000/mipla2/actuator/health';
const frontendUrl = 'http://localhost:5173/';

async function probe(url, signal) {
  try {
    const response = await fetch(url, { signal, redirect: 'manual' });
    if (response.status !== 200 || url === frontendUrl) {
      await response.body?.cancel();
      return response.status === 200 ? 'UP' : `HTTP ${response.status}`;
    }
    const { status } = await response.json();
    return status === 'UP' ? 'UP' : `status=${status}`;
  } catch (error) {
    return error.cause?.code ?? error.name;
  }
}

export async function waitForBackend({
  check = false,
  frontend = false,
  timeoutSeconds = 600,
} = {}) {
  const start = Date.now();
  const deadline = start + timeoutSeconds * 1000;
  let nextReport = start;
  while (Date.now() < deadline) {
    const signal = AbortSignal.timeout(Math.max(1, Math.min(5000, deadline - Date.now())));
    const [api, web] = await Promise.all([
      probe(healthUrl, signal),
      frontend && probe(frontendUrl, signal),
    ]);
    const ready = api === 'UP' && (!frontend || web === 'UP');
    const now = Date.now();
    if (ready || now >= nextReport) {
      console.log(
        `[${Math.floor((now - start) / 1000)}s] Backend: ${api}` +
          (frontend ? ` Frontend: ${web}` : ''),
      );
      nextReport = now + 30_000;
    }
    if (ready || check) return ready;
    await new Promise((resolve) => setTimeout(resolve, Math.min(5000, deadline - now)));
  }
  console.error(
    `起動監視がタイムアウトしました（${timeoutSeconds}秒）。プロセスとログを確認してください。`,
  );
  return false;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const { values } = parseArgs({
    options: { check: { type: 'boolean' }, frontend: { type: 'boolean' } },
  });
  const timeoutSeconds = Number(process.env.BACKEND_STARTUP_TIMEOUT_SECONDS ?? 600);
  if (!Number.isSafeInteger(timeoutSeconds) || timeoutSeconds < 1) {
    console.error('BACKEND_STARTUP_TIMEOUT_SECONDS には正の整数を指定してください。');
    process.exitCode = 2;
  } else if (!(await waitForBackend({ ...values, timeoutSeconds }))) {
    process.exitCode = 1;
  }
}
