import { afterEach, expect, it, vi } from 'vitest';
import { review } from './draftReviews';

const getState = vi.hoisted(() => vi.fn());
vi.mock('@/stores/authStore', () => ({ useAuthStore: { getState } }));

afterEach(() => {
  getState.mockReset();
  vi.unstubAllGlobals();
});

const profile = { user: { userId: 'a', roles: ['ADMIN'] }, currentTenant: { tenantId: 'demo' } };
const ready = { ...profile, tokens: { accessToken: 'restored' } };

it('再読み込み後の一覧はCookieで復元した認証情報を使う', async () => {
  const refreshAccessToken = vi.fn().mockResolvedValue(true);
  getState.mockReturnValueOnce({ ...profile, refreshAccessToken }).mockReturnValue(ready);
  const fetch = vi.fn().mockResolvedValue({ ok: true, json: async () => [] });
  vi.stubGlobal('fetch', fetch);
  await review('demo', '?page=0');
  expect(refreshAccessToken).toHaveBeenCalledTimes(1);
  expect(fetch.mock.calls[0]?.[1].headers.Authorization).toBe('Bearer restored');
});

it.each([
  { ...ready, currentTenant: { tenantId: 'other' } },
  { ...ready, user: { userId: 'b', roles: ['ADMIN'] } },
  { ...ready, user: { userId: 'a', roles: ['USER'] } },
])('復元中に本人・テナント・権限が変わった時は送信しない', async next => {
  getState.mockReturnValueOnce({ ...profile, refreshAccessToken: async () => true }).mockReturnValue(next);
  const fetch = vi.fn();
  vi.stubGlobal('fetch', fetch);
  await expect(review('demo', '/decide', {})).rejects.toThrow('担当権限');
  expect(fetch).not.toHaveBeenCalled();
});
