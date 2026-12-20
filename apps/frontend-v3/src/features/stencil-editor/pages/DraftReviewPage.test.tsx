import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { createMemoryRouter, RouterProvider } from 'react-router-dom';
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
vi.mock('../components/CodeWorkspace', () => ({
  CodeWorkspace: ({
    files,
    change,
    active,
  }: {
    files: Record<string, string>;
    change: (v: Record<string, string>) => void;
    active: boolean;
  }) =>
    active ? (
      <input
        aria-label="files/example.ftl"
        value={files['files/example.ftl'] ?? ''}
        onChange={(e) => change({ ...files, 'files/example.ftl': e.target.value })}
      />
    ) : null,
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
  render(<RouterProvider router={createMemoryRouter([{ path: '/', element: <DraftReviewPage /> }])} />);

describe('ProMarker 版管理・公開', () => {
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

  async function open(workflow: string | null, publisher = true, connected: boolean | null = false) {
    const versions = {
      work: [],
      live: [],
      destinations: [{ scope: 'team:one', workflow, publisher }],
      entries: [entry],
      editable: true,
    };
    http
      .mockResolvedValueOnce(ok(versions))
      .mockResolvedValueOnce(ok(versions))
      .mockResolvedValueOnce(ok(detail));
    if (workflow === 'ON' && publisher) {
      http.mockResolvedValueOnce(
        new Response(JSON.stringify({ connected }), { status: connected === null ? 503 : 200 }),
      );
    }
    show();
    fireEvent.click(await screen.findByText('/example'));
    expect(await screen.findByText('before → <script>after</script>')).toBeVisible();
  }

  it.each([
    ['ON', true, '未接続'],
    [null, true, '公開方法が未設定'],
    ['OFF', false, '公開権限'],
  ] as const)('公開不可 %s %s', async (policy, publisher, reason) => {
    await open(policy, publisher);
    expect(await screen.findByText(new RegExp(reason))).toBeVisible();
    expect(screen.queryByText('直接公開')).toBeNull();
    expect(screen.queryByText('公開を申請')).toBeNull();
    expect(screen.queryByText('確認コードを送信')).toBeNull();
    expect(http).toHaveBeenCalledTimes(policy === 'ON' && publisher ? 4 : 3);
  });

  it('適用済みの承認先には公開担当が申請する', async () => {
    await open('ON', true, true);
    expect(await screen.findByText('公開を申請')).toHaveAttribute('href', '/workflow');
    expect(screen.getByText(/公開 · 公開担当/)).toBeVisible();
    expect(screen.queryByText(/未接続|公開 · 管理者|直接公開/)).toBeNull();
    expect(http.mock.calls[3]![0]).toBe('/mapi/workflow/bindings/promarker.publish');
  });

  it('接続照会失敗時は公開せず、再確認できる', async () => {
    await open('ON', true, null);
    const retry = await screen.findByText('再確認');
    expect(screen.queryByText(/直接公開|公開を申請/)).toBeNull();
    http.mockResolvedValueOnce(new Response(JSON.stringify({ connected: true })));
    fireEvent.click(retry);
    expect(await screen.findByText('公開を申請')).toBeVisible();
  });

  it('指定先・版・指紋・履歴を送信し、競合時の再送を防ぐ', async () => {
    await open('OFF');
    vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValueOnce(true);
    http.mockResolvedValueOnce({ ok: false, status: 409 });
    fireEvent.click(screen.getByText('直接公開'));
    expect(http).toHaveBeenCalledTimes(3);
    fireEvent.click(screen.getByText('直接公開'));
    expect(await screen.findByRole('alert')).toHaveTextContent('差分を再確認');
    expect(screen.getByText('直接公開')).toBeDisabled();
    expect(http).toHaveBeenCalledTimes(4);
    const [url, options] = http.mock.calls[3]!;
    expect(url).toMatch(/reviews\/publish$/);
    expect(options.headers['X-Tenant-ID']).toBe('tenant');
    const { target, pin, active, event } = entry;
    expect(JSON.parse(options.body)).toEqual({ target, pin, active, event });
    vi.restoreAllMocks();
  });

  it('画面を開いた後の公開拒否では、再送せず一覧の更新を促す', async () => {
    await open('OFF');
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    http.mockResolvedValueOnce({ ok: false, status: 403 });
    fireEvent.click(screen.getByText('直接公開'));
    expect(await screen.findByRole('alert')).toHaveTextContent('公開先の設定と担当権限');
    expect(screen.getByText('直接公開')).toBeDisabled();
    expect(screen.getByRole('button', { name: '一覧を更新' })).toBeEnabled();
    expect(http).toHaveBeenCalledTimes(4);
    vi.restoreAllMocks();
  });

  it('テスト生成の後に入力を変えると再検証が必要になる', async () => {
    const key = { id: '/example', serial: '261219C', version: 'v' };
    const versions = {
      work: [key],
      live: [],
      entries: [],
      editable: true,
      destinations: [{ scope: 'team:one', workflow: 'OFF', publisher: true }],
    };
    http
      .mockResolvedValueOnce(ok(versions))
      .mockResolvedValueOnce(ok(versions))
      .mockResolvedValueOnce(ok({ key, files: { 'stencil-settings.yml': 'test' } }))
      .mockResolvedValueOnce(ok({ output: 'pin', outputs: { 'result.txt': 'generated' } }));
    show();
    fireEvent.click(await screen.findByText('編集中'));
    fireEvent.click(await screen.findByText('テスト入力へ'));
    fireEvent.click(screen.getByText('テストを実行'));
    expect(await screen.findByText('版を確定')).toBeEnabled();
    fireEvent.change(screen.getByLabelText('テスト入力（JSON）'), {
      target: { value: '{"different":true}' },
    });
    expect(screen.queryByText('版を確定')).toBeNull();
    expect(screen.queryByText('generated')).toBeNull();
  });
  it('保存後も選択中のファイルと入力を保持し、保存したキーで試行する', async () => {
    const key = { id: '/example', serial: '261219C', version: 'initial' };
    const versions = {
      work: [key],
      live: [],
      entries: [],
      editable: true,
      destinations: [{ scope: 'team:one', workflow: 'OFF', publisher: true }],
    };
    const files = {
      'stencil-settings.yml': 'stencil: {dataElement: [{id: qty}], dataDomain: [{id: qty, type: number}]}',
      'files/example.ftl': 'one',
    };
    http
      .mockResolvedValueOnce(ok(versions))
      .mockResolvedValueOnce(ok(versions))
      .mockResolvedValueOnce(ok({ key, files }))
      .mockResolvedValueOnce(ok({ ...key, version: 'updated' }))
      .mockResolvedValueOnce(ok({ output: 'pin', outputs: { 'out.txt': '5' } }));
    show();
    fireEvent.click(await screen.findByText('編集中'));
    fireEvent.click(await screen.findByText('テスト入力へ'));
    fireEvent.change(screen.getByLabelText('qty'), { target: { value: '5' } });
    fireEvent.click(screen.getByText('編集'));

    fireEvent.change(screen.getByLabelText('files/example.ftl'), { target: { value: 'two' } });
    fireEvent.click(screen.getByText('作業版を保存'));
    await screen.findByText(/の作業版を保存しました/);
    expect(screen.getByLabelText('files/example.ftl')).toHaveValue('two');
    fireEvent.click(screen.getByText('テスト入力へ'));
    expect(screen.getByLabelText('qty')).toHaveValue(5);
    fireEvent.click(screen.getByText('テストを実行'));
    await screen.findByText('版を確定');
    expect(JSON.parse(http.mock.calls.at(-1)![1].body)).toEqual({
      key: { ...key, version: 'updated' },
      inputs: { qty: 5 },
    });
  });
});
