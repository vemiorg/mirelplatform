// The SPA can be opened directly at /login, before any backend GET has seeded
// Spring's CSRF cookie. Axios supplies the X-XSRF-TOKEN header automatically.
const SEED_TIMEOUT_MS = 15_000;
let pendingSeed: Promise<void> | undefined;

function isSameOrigin(url?: string, baseURL?: string): boolean {
  if (typeof location === 'undefined') return false;
  try {
    return new URL(url ?? '', new URL(baseURL ?? '/', location.origin)).origin === location.origin;
  } catch {
    return false;
  }
}

function hasCsrfCookie(): boolean {
  return document.cookie.split(';').some(cookie => {
    const entry = cookie.trim();
    return entry.startsWith('XSRF-TOKEN=') && entry.length > 'XSRF-TOKEN='.length;
  });
}

export function ensureCsrfCookie(method?: string, url?: string, baseURL?: string): Promise<void> {
  if (typeof document === 'undefined' || !isSameOrigin(url, baseURL) ||
      ['GET', 'HEAD', 'OPTIONS', 'TRACE'].includes((method ?? 'GET').toUpperCase()) ||
      hasCsrfCookie()) {
    return Promise.resolve();
  }
  if (!pendingSeed) {
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    const timeout = new Promise<never>((_, reject) => {
      timer = setTimeout(() => {
        reject(new Error('Unable to initialize CSRF protection (timeout)'));
        controller.abort();
      }, SEED_TIMEOUT_MS);
    });
    const request = Promise.resolve().then(() => fetch('/mapi/auth/health', {
      credentials: 'same-origin',
      cache: 'no-store',
      signal: controller.signal,
    })).then((response) => {
      if (!response.ok) {
        throw new Error(`Unable to initialize CSRF protection (HTTP ${response.status})`);
      }
      // A marked response proves CSRF is enabled; a missing visible cookie
      // means the seed failed. Older/disabled profiles omit the marker.
      if (response.headers.get('X-Mirel-CSRF-Required') === 'true' && !hasCsrfCookie()) {
        throw new Error('Unable to initialize CSRF protection (missing cookie)');
      }
    });
    // Race even if a transport never settles after abort; Axios's own timeout
    // starts only after its async request interceptors have completed.
    pendingSeed = Promise.race([request, timeout]).finally(() => {
      clearTimeout(timer);
      pendingSeed = undefined;
    });
  }
  return pendingSeed;
}
