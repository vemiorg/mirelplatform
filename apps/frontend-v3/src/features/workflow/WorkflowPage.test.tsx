import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { createMemoryRouter, RouterProvider } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { WorkflowPage } from './WorkflowPage';
import { fresh, type Home } from './model';

const auth = vi.hoisted(() => ({
  user: { userId: 'a' },
  currentTenant: { tenantId: 't' },
  tokens: { accessToken: 'web' },
}));
vi.mock('@/stores/authStore', () => ({
  useAuthStore: Object.assign((s: (x: typeof auth) => unknown) => s(auth), { getState: () => auth }),
}));
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});
const home: Home = {
  me: { tenant: 't', id: 'a', manager: true },
  directory: { people: { a: { id: 'a', name: '山田', role: 'OWNER', memberships: [] } }, groups: {} },
  forms: [],
  presets: {},
  operations: [],
  designs: [],
  cases: [],
};
const json = (data: unknown, status = 200) => new Response(JSON.stringify(data), { status });
function boot(h: Home = home, state?: unknown) {
  const fetch = vi.fn().mockResolvedValueOnce(json(h));
  vi.stubGlobal('fetch', fetch);
  render(
    <RouterProvider
      router={createMemoryRouter([{ path: '/', element: <WorkflowPage /> }], {
        initialEntries: [{ pathname: '/', state }],
      })}
    />,
  );
  return fetch;
}
const click = async (name: string | RegExp) => fireEvent.click(await screen.findByRole('button', { name }));
function fixture(checkOn: boolean) {
  const definition = {
    id: 'f',
    version: 1,
    flow: { ...fresh(), name: '規程改定', checkOn, checkLabel: '改定範囲を確認' },
    edited: '',
    editor: 'a',
  };
  const item = {
    id: 'case1',
    title: '運用規程',
    target: '規程 第1版',
    applicant: 'b',
    status: 'PENDING',
    next: '承認待ち',
    inbox: true,
    modified: '2026-12-18T13:50:00Z',
  };
  const data = {
    ...item,
    definition,
    history: [],
    step: 0,
    notices: [],
    job: 'NONE',
    revisions: [
      {
        round: 1,
        input: { title: item.title, answers: {} },
        target: { label: item.target },
        route: [{ index: 0, people: ['a'] }],
      },
    ],
  };
  return {
    h: { ...home, me: { ...home.me, manager: false }, cases: [item] },
    view: { assigned: true, revision: 0, data, next: item.next },
  };
}

describe('共通ワークフロー', () => {
  it('一覧から単独フローを作成し、初期OFFの承認チェックを有効にして下書き保存', async () => {
    const fetch = boot();
    await click('新規作成');
    fireEvent.change(screen.getByLabelText('フロー名'), { target: { value: '規程改定' } });
    await click('フォーム');
    expect(screen.queryByLabelText('チェック項目（必須）')).toBeNull();
    const toggle = screen.getByRole('switch');
    expect(toggle).not.toBeChecked();
    fireEvent.click(toggle);
    fireEvent.change(screen.getByLabelText('チェック項目（必須）'), { target: { value: '改定範囲を確認' } });
    fetch.mockResolvedValueOnce(json({})).mockResolvedValueOnce(json(home));
    await click('下書き保存');
    await screen.findByText(/の下書きを保存しました/);
    expect(fetch.mock.calls[1][0]).toBe('/mapi/workflow/flows');
    expect(JSON.parse(fetch.mock.calls[1][1].body)).toMatchObject({
      revision: -1,
      publish: false,
      flow: { operation: '', checkOn: true, checkLabel: '改定範囲を確認' },
    });
  });
  it('未確認時は承認だけを抑止し、受付後に番号・対象版・結果を表示', async () => {
    const { h, view } = fixture(true);
    const fetch = boot(h).mockResolvedValueOnce(json(view));
    await click('開く');
    const approve = await screen.findByRole('button', { name: '承認する' });
    expect(approve).toBeDisabled();
    fireEvent.change(screen.getByRole('textbox'), { target: { value: '理由' } });
    expect(screen.getByText('差戻し')).toBeEnabled();
    fireEvent.click(screen.getByRole('checkbox'));
    let resolve!: (v: Response) => void;
    fetch.mockReturnValueOnce(
      new Promise<Response>((r) => {
        resolve = r;
      }),
    );
    fireEvent.click(approve);
    expect(approve).toBeDisabled();
    expect(screen.getByRole('status')).toHaveTextContent('処理中');
    const cmd = JSON.parse(fetch.mock.calls[2][1].body);
    expect(cmd).toMatchObject({ action: 'APPROVE', checked: true, caseId: 'case1' });
    resolve(
      json({
        ...view,
        assigned: false,
        revision: 1,
        next: '承認完了',
        data: {
          ...view.data,
          status: 'APPROVED',
          step: 1,
          history: [
            { actor: 'a', message: '承認しました', requestId: cmd.requestId, at: '2026-12-18T13:50:00Z' },
          ],
        },
      }),
    );
    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent(/承認しました.*case1.*規程 第1版.*承認完了/),
    );
  });
  it('OFFではチェックを表示せず、通信断では再送せず履歴照会を優先', async () => {
    const { h, view } = fixture(false);
    const fetch = boot(h).mockResolvedValueOnce(json(view)).mockRejectedValueOnce(new Error());
    await click('開く');
    await click('承認する');
    expect(screen.queryByRole('checkbox')).toBeNull();
    expect(await screen.findByRole('alert')).toHaveTextContent('受付結果が不明');
    expect(screen.getByRole('button', { name: '承認する' })).toBeDisabled();
    fetch.mockResolvedValueOnce(json(view));
    await click('履歴を照会');
    expect(fetch.mock.calls[3][0]).toBe('/mapi/workflow/cases/case1');
    expect(fetch.mock.calls.filter(([url]) => url.endsWith('/commands'))).toHaveLength(1);
  });
  it('入力不備では回答を維持し成功を表示しない', async () => {
    const { h, view } = fixture(false);
    boot(h)
      .mockResolvedValueOnce(json(view))
      .mockResolvedValueOnce(json({ message: '入力が必要です' }, 422));
    await click('開く');
    const box = await screen.findByRole('textbox');
    fireEvent.change(box, { target: { value: '回答' } });
    await click('承認する');
    expect(await screen.findByRole('alert')).toHaveTextContent('入力が必要です');
    expect(box).toHaveValue('回答');
    expect(screen.getByRole('status')).not.toHaveTextContent('承認しました');
  });
});

it('版管理から引き継いだ対象と適用版を固定し、影響大の申請では追加回答を必須にする', async () => {
  const operation = 'promarker.publish';
  const resource = {
    scope: 'team',
    id: '/example',
    serial: '261219B',
    active: '261219A',
    event: '9007199254740993',
    pin: 'f'.repeat(64),
  };
  const flow = {
    ...fresh(),
    name: '公開依頼',
    operation,
    fields: [{ key: 'impact', label: '影響範囲', required: 'HIGH' as const }],
  };
  const h = {
    ...home,
    operations: [operation],
    forms: [{ flow, version: 3, id: 'def', editor: 'a', edited: '' }],
  };
  const fetch = boot(h, { tenant: 't', actor: 'a', operation, resource });
  await click('公開依頼 で申請');
  const field = screen.getByLabelText(/影響範囲/);
  expect(field).not.toBeRequired();
  fireEvent.click(screen.getByRole('switch'));
  expect(field).toBeRequired();
  fireEvent.change(field, { target: { value: '全社' } });
  fetch.mockResolvedValueOnce(json({ message: '対象版を再確認してください' }, 422));
  fireEvent.click(screen.getAllByRole('button', { name: '申請する' }).at(-1)!);
  expect(await screen.findByRole('alert')).toHaveTextContent('対象版を再確認');
  expect(JSON.parse(fetch.mock.calls[1][1].body)).toMatchObject({
    action: 'SUBMIT',
    submission: { resource, flowId: 'def', version: 3, answers: { impact: '全社' }, high: true },
  });
  expect(field).toHaveValue('全社');
});
it('ほかのテナントの起動情報は使用しない', async () => {
  boot(home, {
    tenant: 'another',
    actor: 'a',
    operation: 'promarker.publish',
    resource: { id: '他社の対象' },
  });
  expect(await screen.findByText('新規作成')).toBeVisible();
  expect(screen.queryByText(/他社の対象/)).toBeNull();
});

it.each([
  ['/example 261219B の公開', '/example 261219C の公開'],
  ['月次の公開依頼', '月次の公開依頼'],
])('差戻し後に版を変更すると自動件名だけを更新する（%s）', async (title, expected) => {
  const { h, view } = fixture(false);
  const operation = 'promarker.publish';
  const resource = {
    scope: 'team',
    id: '/example',
    serial: '261219B',
    active: '261219A',
    event: '7',
    pin: 'b'.repeat(64),
  };
  const next = { ...resource, serial: '261219C', pin: 'c'.repeat(64) };
  const item = { ...h.cases[0]!, status: 'RETURNED', applicant: 'a', title, operation, resource };
  const { definition, revisions } = view.data;
  const data = {
    ...view.data,
    ...item,
    definition: { ...definition, flow: { ...definition.flow, operation } },
    revisions: [{ ...revisions[0], input: { title, resource, current: '', answers: {} } }],
  };
  const fetch = boot({ ...h, cases: [item] }, { tenant: 't', actor: 'a', operation, resource: next })
    .mockResolvedValueOnce(json({ ...view, data }))
    .mockResolvedValueOnce(json({ message: '再確認してください' }, 422));
  await click(/この版で再申請/);
  expect(await screen.findByLabelText('件名')).toHaveValue(expected);
  await click('再申請する');
  await screen.findByRole('alert');
  expect(JSON.parse(fetch.mock.calls[2]![1].body)).toMatchObject({
    action: 'RESUBMIT',
    submission: { title: expected, resource: next },
  });
});
