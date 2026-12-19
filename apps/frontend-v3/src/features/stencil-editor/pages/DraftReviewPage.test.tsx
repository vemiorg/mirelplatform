import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DraftReviewPage } from './DraftReviewPage';

const state = vi.hoisted(() => ({
  user: { userId: 'bob', roles: ['ADMIN'] },
  currentTenant: { tenantId: 'tenant', displayName: '開発チーム' },
  tokens: { accessToken: 'sample' },
}));
vi.mock('@/stores/authStore', () => ({
  useAuthStore: Object.assign((select: (value: typeof state) => unknown) => select(state), {
    getState: () => state,
  }),
}));
vi.mock('../components/DiffViewer', () => ({
  DiffViewer: ({ oldValue, newValue }: { oldValue: string; newValue: string }) => (
    <pre>
      {oldValue} → {newValue}
    </pre>
  ),
}));

const entry = {
  target: { scope: 'team:one', id: '/example', serial: '261219B' },
  active: '261219A',
  pin: 'a'.repeat(64),
  event: '9007199254740993',
  author: 'alice',
  submitted: '2026-12-19T03:00:00Z',
  source: 'org/repo',
  request: 'r',
  output: 'o',
  approved: false,
  published: false,
  canApprove: true,
  canPublish: false,
};
const detail = {
  entry,
  current: { 'a.ftl': 'before' },
  draft: { 'a.ftl': '<script>after</script>' },
  history: [],
};
const http = vi.fn();
const ok = (value: unknown) => ({ ok: true, json: async () => value });
const show = () =>
  render(
    <MemoryRouter>
      <DraftReviewPage />
    </MemoryRouter>,
  );

describe('ProMarker 下書きレビュー', () => {
  beforeEach(() => {
    state.user.roles = ['ADMIN'];
    vi.stubGlobal('fetch', http);
  });
  afterEach(() => {
    cleanup();
    http.mockReset();
    vi.unstubAllGlobals();
  });

  it('一般ユーザーは下書きを取得しない', () => {
    state.user.roles = ['USER'];
    show();
    expect(screen.getByRole('alert')).toHaveTextContent('管理者権限');
    expect(http).not.toHaveBeenCalled();
  });

  it('原本をテキストとして比較し、同じ操作だけを確認する。競合は再送しない', async () => {
    http
      .mockResolvedValueOnce(ok([entry]))
      .mockResolvedValueOnce(ok(detail))
      .mockResolvedValueOnce(ok({ sent: true }))
      .mockResolvedValueOnce({ ok: false, status: 409 });
    show();
    expect(await screen.findByText('before → <script>after</script>')).toBeVisible();
    const send = screen.getByText('確認コードを送信');
    expect(send).toBeDisabled();
    fireEvent.change(screen.getByLabelText('検証の証跡'), { target: { value: 'CI-123' } });
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(send);
    fireEvent.change(await screen.findByLabelText(/メールの確認コード/), { target: { value: '12345678' } });
    expect(screen.getByLabelText('検証の証跡')).toBeDisabled();
    fireEvent.click(screen.getByText('承認を確定'));
    expect(await screen.findByRole('alert')).toHaveTextContent('差分を再確認');
    expect(http).toHaveBeenCalledTimes(4);
    const [, options] = http.mock.calls[3]!;
    expect(options.cache).toBe('no-store');
    expect(options.headers['X-Tenant-ID']).toBe('tenant');
    expect(JSON.parse(options.body)).toEqual({
      decision: {
        target: entry.target,
        active: entry.active,
        pin: entry.pin,
        event: entry.event,
        action: 'approve',
        evidence: 'CI-123',
      },
      code: '12345678',
    });
  });

  it('公開権限がない場合は承認済みでも操作できない', async () => {
    const readOnly = { ...entry, approved: true, canApprove: false };
    http.mockResolvedValueOnce(ok([readOnly])).mockResolvedValueOnce(ok({ ...detail, entry: readOnly }));
    show();
    await waitFor(() => expect(screen.getByText(/実行できる操作はありません/)).toBeVisible());
    expect(screen.queryByText('確認コードを送信')).toBeNull();
  });
});
