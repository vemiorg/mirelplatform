import { useCallback, useEffect, useRef, useState } from 'react';
import { Link, useLocation, useBlocker, useBeforeUnload } from 'react-router-dom';
import { Copy, FilePenLine, GitFork, Inbox, ListChecks, Plus, RefreshCw, Send } from 'lucide-react';
import { useAuthStore } from '@/stores/authStore';
import {
  api,
  date,
  operation,
  person,
  Rejected,
  uid,
  type Definition,
  type Design,
  type Home,
  type ResourceRef,
  type Run,
  type View,
} from './model';
import { Editor } from './Editor';
import { CasePage } from './Cases';
import './workflow.css';

const menus = ['フロー一覧', '申請する', '受信箱', '案件一覧'];
const icons = [GitFork, Send, Inbox, ListChecks];
type Page =
  { editor: true; design?: Design } | { definition: Definition; view?: View; resource?: ResourceRef };
function Policy({ home, run }: { home: Home; run: Run }) {
  const [mode, set] = useState('');
  const selected = home.forms.find((f) => f.flow.operation === 'promarker.publish');
  function change(next?: string) {
    if (
      next &&
      !window.confirm(
        next === 'ON'
          ? '「' + selected?.flow.name + '」で承認後に公開しますか？'
          : '直接公開に変更しますか？ 権限者は承認を経ずに公開できるようになります。',
      )
    )
      return;
    run(
      async () => {
        const result = await api<{ mode: string }>(home.me.tenant, '/policy', {
          operation: 'promarker.publish',
          expected: mode,
          selected: next,
        });
        set(result.mode);
      },
      next ? '公開方法を変更中' : '公開方法を照会中',
    );
  }
  return (
    <details className="panel">
      <summary>ProMarker の公開方法</summary>
      <p>このテナント全体に適用します。変更には公開方法の管理権限が必要です。</p>
      <div className="line">
        <button onClick={() => change()}>現在の設定を確認</button>
        {mode && (
          <b role="status">
            {mode === 'OFF'
              ? '権限者が直接公開'
              : mode === 'ON'
                ? '承認後に公開 ・ ' + (selected?.flow.name || '未接続')
                : '未設定 ・ 公開停止中'}
          </b>
        )}
      </div>
      {mode && (
        <div className="line">
          <button disabled={!selected || mode === 'ON'} onClick={() => change('ON')}>
            承認後に公開
          </button>
          <button disabled={mode === 'OFF'} onClick={() => change('OFF')}>
            権限者が直接公開
          </button>
        </div>
      )}
    </details>
  );
}
function Versions({ home, id, run }: { home: Home; id: string; run: Run }) {
  const [rows, set] = useState<Definition[]>();
  return (
    <details
      onToggle={(e) => {
        if (e.currentTarget.open && !rows)
          run(async () => set(await api<Definition[]>(home.me.tenant, '/flows/' + id + '/versions')));
      }}
    >
      <summary>版履歴</summary>
      <small>{id}</small>
      {rows?.map((d) => (
        <article key={d.version}>
          <b>
            v{d.version} {d.flow.name}
          </b>
          <small>
            {date(d.edited)} ・ {person(home, d.editor)}
          </small>
          {d.flow.steps.map((s) => s.name).join(' → ')}
          <small>承認チェック {d.flow.checkOn ? d.flow.checkLabel + '（必須）' : 'なし'}</small>
        </article>
      ))}
    </details>
  );
}
function Workspace({ tenant, resource, source }: { tenant: string; resource?: ResourceRef; source: string }) {
  const [home, set] = useState<Home>(),
    [tab, open] = useState(-1),
    [page, go] = useState<Page>(),
    [query, search] = useState('');
  const [busy, wait] = useState(''),
    [error, fail] = useState(''),
    [message, notify] = useState('');
  const [dirty, mark] = useState(false);
  const discard = () => !dirty || window.confirm('未保存の変更を破棄して移動しますか？');
  useBlocker(() => !discard());
  useBeforeUnload(
    useCallback(
      (e) => {
        if (dirty) {
          e.preventDefault();
          e.returnValue = true;
        }
      },
      [dirty],
    ),
  );
  const locked = useRef(false),
    top = useRef<HTMLDivElement>(null);
  const run = useCallback<Run>(async (fn, label = '読み込み中') => {
    if (locked.current) return;
    locked.current = true;
    wait(label);
    fail('');
    notify('');
    try {
      await fn();
    } catch (e) {
      fail(e instanceof Rejected ? e.message : '通信結果を確認できません。一覧を更新してください。');
    } finally {
      locked.current = false;
      wait('');
      top.current?.scrollIntoView?.({ block: 'nearest' });
    }
  }, []);
  const reload = useCallback(async () => {
    set(await api<Home>(tenant));
  }, [tenant]);
  useEffect(() => {
    let active = true;
    void api<Home>(tenant)
      .then((data) => {
        if (active) set(data);
      })
      .catch(() => {
        if (active) fail('一覧を取得できません。ログイン状態と所属を確認してください');
      });
    return () => {
      active = false;
    };
  }, [tenant]);
  const { pathname } = useLocation();
  const initialTab: Record<string, number> = {
    '/workflow/process': home?.me.manager ? 0 : 1,
    '/workflow/apply': 1,
    '/workflow/tasks': 2,
    '/workflow/audit': 3,
  };
  const current = tab === -1 ? (resource ? 1 : (initialTab[pathname] ?? (home?.me.manager ? 0 : 2))) : tab;
  function visit(i: number, msg = '') {
    if (!discard()) return;
    run(async () => {
      await reload();
      mark(false);
      open(i);
      go(undefined);
      search('');
      notify(msg);
    });
  }
  const show = useCallback((view: View, text: string, target?: string) => {
    go({ definition: view.data.definition, view });
    if (text)
      notify(text + ' 案件 ' + view.data.id + ' ' + (target ?? view.data.revisions.at(-1)?.target.label));
  }, []);
  const view = page && 'view' in page ? page.view : undefined;
  const designs = home?.designs.filter((d) =>
    [
      d.value.draft?.name,
      d.value.live?.flow.name,
      d.id,
      operation((d.value.draft || d.value.live?.flow)?.operation || ''),
    ]
      .join(' ')
      .includes(query),
  );
  const cases = home?.cases.filter(
    (c) =>
      (current !== 2 || c.inbox) &&
      [c.id, c.title, c.next, c.target, person(home, c.applicant)].join(' ').includes(query),
  );
  const binding = source && home?.forms.find((d) => d.flow.operation === source);
  function detail(id: string, revise = false) {
    run(async () => {
      const v = await api<View>(tenant, '/cases/' + id);
      if (revise) go({ definition: v.data.definition, view: v, resource });
      else show(v, '');
    });
  }
  return (
    <div className="wf">
      <header>
        <GitFork />
        <h1>ワークフロー</h1>
        <i />
        <small>{tenant}</small>
        <button disabled={!!busy} onClick={() => visit(current)}>
          <RefreshCw />
          一覧を更新
        </button>
      </header>
      <nav>
        {menus.map((m, i) => {
          const Icon = icons[i]!;
          return (
            (i !== 0 || home?.me.manager) && (
              <button key={m} disabled={!!busy} aria-pressed={current === i} onClick={() => visit(i)}>
                <Icon />
                {m}
                {i === 2 && <b>{home?.cases.filter((c) => c.inbox).length}</b>}
              </button>
            )
          );
        })}
      </nav>
      <div ref={top} className="feedback" role="status" aria-live="polite">
        {busy ||
          (message && (
            <>
              {message}
              <b>{view?.next}</b>
            </>
          ))}
      </div>
      {error && (
        <p role="alert" className="warning">
          {error}
        </p>
      )}
      {!home && !error && <p role="status">一覧を読み込み中</p>}
      {home && (
        <fieldset disabled={!!busy} aria-busy={!!busy}>
          {page ? (
            'editor' in page ? (
              <Editor
                home={home}
                design={page.design}
                mark={mark}
                run={run}
                reload={reload}
                back={() => visit(0)}
                done={async (msg) => {
                  await reload();
                  mark(false);
                  go(undefined);
                  open(0);
                  search('');
                  notify(msg);
                }}
              />
            ) : (
              <CasePage
                key={(view?.data.id || 'start') + '-' + view?.revision}
                home={home}
                run={run}
                back={() => visit(current)}
                show={show}
                {...page}
              />
            )
          ) : (
            <>
              <header>
                <h2>{menus[current]}</h2>
                <i />
                {current !== 1 && (
                  <input
                    type="search"
                    placeholder={current ? '案件名・申請者を検索' : 'フロー名・申請元を検索'}
                    aria-label="検索"
                    value={query}
                    onChange={(e) => search(e.target.value)}
                  />
                )}
                {current === 0 && (
                  <button className="primary" onClick={() => go({ editor: true })}>
                    <Plus />
                    新規作成
                  </button>
                )}
              </header>
              {current === 0 && home.operations.includes('promarker.publish') && (
                <Policy home={home} run={run} />
              )}
              {current === 0 && (
                <div className="table">
                  <table>
                    <thead>
                      <tr>
                        <th>フロー名 ／ 申請元</th>
                        <th>状態</th>
                        <th>最終編集</th>
                        <th>操作</th>
                      </tr>
                    </thead>
                    <tbody>
                      {designs?.map((d) => {
                        const { live, draft, edited, editor } = d.value,
                          f = (draft || live?.flow)!;
                        return (
                          <tr key={d.id}>
                            <td>
                              <b>{f.name}</b>
                              {live && <Versions home={home} id={d.id} run={run} />}
                              <small>
                                {operation(f.operation)} {f.steps.length}工程
                              </small>
                            </td>
                            <td>
                              {live && (
                                <em>
                                  {home.forms.some((x) => x.id === d.id) ? '適用中' : '適用終了'} v
                                  {live.version}
                                </em>
                              )}
                              {draft && <small>下書きあり</small>}
                            </td>
                            <td>
                              {date(edited)}
                              <small>{person(home, editor)}</small>
                            </td>
                            <td>
                              <div className="line">
                                <button onClick={() => go({ editor: true, design: d })}>
                                  <FilePenLine />
                                  {draft ? '編集を再開' : '編集'}
                                </button>
                                <button
                                  onClick={() =>
                                    go({
                                      editor: true,
                                      design: {
                                        id: uid(),
                                        revision: -1,
                                        value: {
                                          draft: {
                                            ...f,
                                            name: f.name + ' のコピー',
                                          },
                                          editor: '',
                                          edited: '',
                                        },
                                      },
                                    })
                                  }
                                >
                                  <Copy />
                                  複製
                                </button>
                                {draft && (
                                  <button
                                    onClick={() => {
                                      if (window.confirm('下書きを破棄しますか？'))
                                        run(async () => {
                                          await api(
                                            tenant,
                                            '/flows/' + d.id + '/draft?revision=' + d.revision,
                                            undefined,
                                            'DELETE',
                                          );
                                          await reload();
                                          notify('下書きを破棄しました');
                                        });
                                    }}
                                  >
                                    破棄
                                  </button>
                                )}
                              </div>
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                  {!designs?.length && <p>該当するフローはありません。</p>}
                </div>
              )}
              {current === 1 && (
                <section className="panel">
                  {resource && (
                    <div className="target">
                      <h3>
                        {resource.id} ・ {resource.serial} → {resource.scope}
                      </h3>
                      {binding && home.operations.includes(source) ? (
                        <button className="primary" onClick={() => go({ definition: binding, resource })}>
                          {binding.flow.name} で申請
                        </button>
                      ) : (
                        <p>承認先が未接続です。管理者にフローの適用を依頼してください。</p>
                      )}
                      {home.cases
                        .filter(
                          (x) =>
                            x.status === 'RETURNED' &&
                            x.applicant === home.me.id &&
                            x.operation === source &&
                            x.resource?.id === resource.id &&
                            x.resource.scope === resource.scope,
                        )
                        .map((x) => (
                          <button key={x.id} onClick={() => detail(x.id, true)}>
                            「{x.title}」をこの版で再申請
                          </button>
                        ))}
                    </div>
                  )}
                  {home.forms.map((d) =>
                    d.flow.operation ? (
                      <div className="row" key={d.id}>
                        <b>{d.flow.name}</b>
                        {d.flow.operation === 'promarker.publish' ? (
                          <Link to="/promarker/reviews">ProMarker の版管理で対象を選ぶ →</Link>
                        ) : (
                          operation(d.flow.operation)
                        )}
                      </div>
                    ) : (
                      <button key={d.id} className="preset" onClick={() => go({ definition: d })}>
                        <b>{d.flow.name}</b>
                        {d.flow.steps.map((s) => s.name).join(' → ')}
                      </button>
                    ),
                  )}
                  {!home.forms.length && <p>申請できるフローがありません。</p>}
                </section>
              )}
              {current >= 2 && (
                <div className="table">
                  <table>
                    <thead>
                      <tr>
                        <th>案件 ／ 対象版</th>
                        <th>申請者</th>
                        <th>現在の状況</th>
                        <th>最終更新</th>
                        <th>操作</th>
                      </tr>
                    </thead>
                    <tbody>
                      {cases?.map((c) => (
                        <tr key={c.id}>
                          <td>
                            <b>{c.title}</b>
                            <small>{c.target}</small>
                          </td>
                          <td>{person(home, c.applicant)}</td>
                          <td>{c.next}</td>
                          <td>{date(c.modified)}</td>
                          <td>
                            <button onClick={() => detail(c.id)}>開く</button>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                  {!cases?.length && <p>該当する案件はありません。</p>}
                </div>
              )}
            </>
          )}
        </fieldset>
      )}
    </div>
  );
}
export function WorkflowPage() {
  const tenant = useAuthStore((s) => s.currentTenant?.tenantId),
    id = useAuthStore((s) => s.user?.userId);
  const { state, key } = useLocation();
  return tenant && id ? (
    <Workspace
      key={[tenant, id, key].join('/')}
      tenant={tenant}
      source={state?.operation}
      resource={state?.tenant === tenant && state?.actor === id ? state.resource : undefined}
    />
  ) : (
    <p>テナントを選択してください。</p>
  );
}
