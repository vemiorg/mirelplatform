import assert from 'node:assert/strict';
import test from 'node:test';
import { waitForBackend } from './wait-for-backend.mjs';

const up = () => Response.json({ status: 'UP' });

test('keeps waiting past 180s until HTTP 200 and top-level UP', async (t) => {
  t.mock.timers.enable({ apis: ['Date', 'setTimeout'], now: 1 });
  const responses = [
    () => {
      throw new Error('connection refused');
    },
    () => Response.json({ status: 'UP' }, { status: 503 }),
    () => new Response('<html>login</html>'),
    () => Response.json({ status: 'DOWN', components: { db: { status: 'UP' } } }),
    up,
  ];
  t.mock.method(globalThis, 'fetch', async (url) => {
    assert.equal(url, 'http://127.0.0.1:3000/mipla2/actuator/health');
    return responses.shift()();
  });
  const result = waitForBackend();
  for (let i = 0; i < 4; i++) {
    await new Promise((resolve) => setImmediate(resolve));
    t.mock.timers.tick(50_000);
  }
  assert.equal(await result, true);
  assert.equal(responses.length, 0);
});

test('single check rejects redirects and a frontend error', async (t) => {
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    assert.equal(options.redirect, 'manual');
    return url.includes(':5173') ? new Response('', { status: 500 }) : up();
  });
  assert.equal(await waitForBackend({ check: true }), true);
  assert.equal(await waitForBackend({ check: true, frontend: true }), false);
});

test('timeout returns failure without another probe', async (t) => {
  t.mock.timers.enable({ apis: ['Date', 'setTimeout'], now: 1 });
  const fetch = t.mock.method(globalThis, 'fetch', async () => new Response('', { status: 503 }));
  const result = waitForBackend({ timeoutSeconds: 1 });
  await new Promise((resolve) => setImmediate(resolve));
  t.mock.timers.tick(1000);
  assert.equal(await result, false);
  assert.equal(fetch.mock.callCount(), 1);
});
