import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest';
import { ensureCsrfCookie } from './csrf';

beforeEach(() => vi.stubGlobal('location', { origin: 'https://mirel.example' }));
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('CSRF initialization', () => {
  it('seeds a direct login before the first unsafe request, deduplicating concurrent writes', async () => {
    const document = { cookie: '' };
    vi.stubGlobal('document', document);
    const fetch = vi.fn(async () => {
      document.cookie = 'XSRF-TOKEN=synthetic';
      return { ok: true, headers: new Headers({ 'X-Mirel-CSRF-Required': 'true' }) };
    });
    vi.stubGlobal('fetch', fetch);

    await Promise.all([ensureCsrfCookie('post'), ensureCsrfCookie('put')]);
    expect(fetch).toHaveBeenCalledOnce();
    expect(fetch).toHaveBeenCalledWith('/mapi/auth/health', { credentials: 'same-origin', cache: 'no-store', signal: expect.any(AbortSignal) });
    await ensureCsrfCookie('delete');
    expect(fetch).toHaveBeenCalledOnce();
  });

  it('does not seed safe requests or when a token already exists', async () => {
    const document = { cookie: '' };
    vi.stubGlobal('document', document);
    const fetch = vi.fn();
    vi.stubGlobal('fetch', fetch);
    await Promise.all(['get', 'HEAD', 'OPTIONS', 'trace', undefined].map(method => ensureCsrfCookie(method)));
    await ensureCsrfCookie('POST', 'https://external.example/path', '/mapi');
    await ensureCsrfCookie('POST', '/write', 'https://external.example/');
    await ensureCsrfCookie('POST', '//external.example/write', '/mapi');
    document.cookie = 'other=1; XSRF-TOKEN=synthetic';
    await ensureCsrfCookie('patch');
    expect(fetch).not.toHaveBeenCalled();
  });

  it('aborts a stalled seed at the deadline, releases all waiters, and allows retry', async () => {
    vi.useFakeTimers();
    vi.stubGlobal('document', { cookie: '' });
    const fetch = vi.fn()
      .mockImplementationOnce(() => new Promise(() => {}))
      .mockResolvedValueOnce({ ok: true, headers: new Headers() });
    vi.stubGlobal('fetch', fetch);

    const first = expect(ensureCsrfCookie('POST')).rejects.toThrow('timeout');
    const second = expect(ensureCsrfCookie('PUT')).rejects.toThrow('timeout');
    await vi.advanceTimersByTimeAsync(14_999);
    expect(fetch).toHaveBeenCalledOnce();
    const signal = fetch.mock.calls[0][1].signal as AbortSignal;
    expect(signal.aborted).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    await Promise.all([first, second]);
    expect(signal.aborted).toBe(true);
    expect(vi.getTimerCount()).toBe(0);

    await expect(ensureCsrfCookie('POST')).resolves.toBeUndefined();
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('fails closed on a marked seed without a visible cookie, but supports disabled profiles', async () => {
    const document = { cookie: '' };
    vi.stubGlobal('document', document);
    const fetch = vi.fn()
      .mockResolvedValueOnce({ ok: true, headers: new Headers({ 'X-Mirel-CSRF-Required': 'true' }) })
      .mockResolvedValueOnce({ ok: true, headers: new Headers() });
    vi.stubGlobal('fetch', fetch);
    await expect(ensureCsrfCookie('POST')).rejects.toThrow('missing cookie');
    await expect(ensureCsrfCookie('POST')).resolves.toBeUndefined();
    expect(fetch).toHaveBeenCalledTimes(2);
  });

  it('does not swallow a failed seed and permits a subsequent legitimate retry', async () => {
    vi.stubGlobal('document', { cookie: '' });
    const fetch = vi.fn().mockResolvedValueOnce({ ok: false, status: 503 }).mockResolvedValueOnce({ ok: true, headers: new Headers() });
    vi.stubGlobal('fetch', fetch);
    await expect(ensureCsrfCookie('POST')).rejects.toThrow('HTTP 503');
    await expect(ensureCsrfCookie('POST')).resolves.toBeUndefined();
    expect(fetch).toHaveBeenCalledTimes(2);
  });
});
