import { useEffect, useState } from 'react';
import { ArrowLeft, Check, RefreshCw, Send } from 'lucide-react';
import { VersionChanges } from '@/features/stencil-editor/components/VersionChanges';
import { Affiliation, Toggle } from './Editor';
import {
  api,
  conditions,
  date,
  kinds,
  person,
  Rejected,
  uid,
  type Definition,
  type Home,
  type ResourceRef,
  type Run,
  type Submission,
  type View,
} from './model';

type Action = {
  action: string;
  checked?: boolean;
  comment?: string;
  notice?: number;
  submission?: Submission;
};
type Props = {
  home: Home;
  run: Run;
  back: () => void;
  show: (v: View, msg: string, target?: string) => void;
  view?: View;
  definition: Definition;
  resource?: ResourceRef;
};
function Snapshot({ target }: { target: ResourceRef }) {
  return (
    <div className="target">
      <b>
        {target.id} ・ {target.serial}
      </b>
      <p>
        対象範囲 {target.scope} 現行版 {target.active || '初回'} 履歴番号 {target.event}
      </p>
      <small>SHA-256 {target.pin}</small>
    </div>
  );
}
function Changes({ tenant, id, p }: { tenant: string; id: string; p: ResourceRef }) {
  const [files, set] = useState<{
      before: Record<string, string>;
      after: Record<string, string>;
    }>(),
    [error, fail] = useState('');
  return (
    <details>
      <summary
        onClick={() => {
          if (!files)
            api<typeof files>(tenant, '/cases/' + id + '/changes')
              .then(set)
              .catch(() => fail('差分を取得できません。公開状況と担当権限を確認してください。'));
        }}
      >
        申請時の公開版との差分
      </summary>
      {files ? <VersionChanges {...files} from={p.active || '初回'} to={p.serial} /> : error || '取得中'}
    </details>
  );
}
function suggestedTitle(resource: ResourceRef, operation: string) {
  const suffix = operation === 'promarker.publish' ? 'の公開' : 'の申請';
  return `${resource.id} ${resource.serial} ${suffix}`;
}
export function CasePage({ home, view, definition, resource, run, back, show }: Props) {
  const c = view?.data,
    latest = c?.revisions.at(-1),
    flow = definition.flow,
    me = home.me;
  const mine = c?.applicant === me.id;
  const writing = !c || (mine && c.status === 'RETURNED');
  const [input, set] = useState<Submission>(() => {
    const previous = latest?.input;
    if (previous) {
      if (!resource) return previous;
      const automatic =
        previous.resource && previous.title === suggestedTitle(previous.resource, flow.operation);
      return {
        ...previous,
        resource,
        title: automatic ? suggestedTitle(resource, flow.operation) : previous.title,
      };
    }
    return {
      flowId: definition.id,
      version: definition.version,
      current: '',
      answers: {},
      high: false,
      title: resource ? suggestedTitle(resource, flow.operation) : '',
      resource,
    };
  });
  const [comment, note] = useState(''),
    [checked, tick] = useState(false);
  const [pending, hold] = useState<Action & { requestId: string }>(),
    [code, enter] = useState(''),
    [unknown, block] = useState(false);
  const step = c && flow.steps[c.step],
    approval = step?.kind === 'APPROVE';
  const read = (id: string) => api<View>(me.tenant, '/cases/' + id);
  useEffect(() => {
    if (!c || !['READY', 'RUNNING'].includes(c.job)) return;
    let active = true;
    const timer = setInterval(() => {
      void api<View>(me.tenant, '/cases/' + c.id)
        .then((v) => {
          if (active && v.revision !== view?.revision) show(v, '');
        })
        .catch(() => {});
    }, 3000);
    return () => {
      active = false;
      clearInterval(timer);
    };
  }, [c, me.tenant, show, view?.revision]);
  function request(x: Action, confirm = false) {
    const cmd = {
      ...x,
      requestId: confirm && pending ? pending.requestId : uid(),
      caseId: c?.id,
      revision: view?.revision ?? -1,
      code: confirm ? code : null,
    };
    const need =
      flow.reauth &&
      ['SUBMIT', 'RESUBMIT', 'CONFIRM', 'APPROVE', 'DENY', 'RETURN'].includes(cmd.action) &&
      !confirm;
    run(
      async () => {
        if (need) {
          await api(me.tenant, '/confirmation', cmd);
          hold(cmd);
          return;
        }
        try {
          const v = await api<View>(me.tenant, '/commands', cmd);
          const event = v.data.history.find((e) => e.requestId === cmd.requestId && e.actor === me.id);
          show(v, event?.message || '履歴を取得しました', event?.target);
        } catch (e) {
          if (e instanceof Rejected) {
            if (confirm) {
              hold(undefined);
              enter('');
            }
            throw e;
          }
          hold({ ...cmd, code: null } as Action & { requestId: string });
          block(true);
        }
      },
      need ? '確認コードを送信中' : '処理中です。完了するまでお待ちください',
    );
  }
  function inspect() {
    if (!pending) return;
    run(async () => {
      const v = await read(c?.id || pending.requestId);
      const event = v.data.history.find((x) => x.requestId === pending.requestId && x.actor === me.id);
      if (event) show(v, event.message, event.target);
      else throw new Rejected('履歴にまだ反映されていません。時間をおいて照会してください。');
    }, '操作履歴を照会中');
  }
  const target = input.resource;
  return (
    <>
      <header>
        <button onClick={back}>
          <ArrowLeft />
          一覧へ
        </button>
        <h2>
          {flow.name}{' '}
          <small>
            フロー v{definition.version}
            {c && ' 案件 ' + c.id}
          </small>
        </h2>
        <i />
        {view && (
          <button onClick={() => run(async () => show(await read(view.data.id), '最新の状態を取得しました'))}>
            <RefreshCw />
            更新
          </button>
        )}
      </header>
      {unknown ? (
        <div className="warning" role="alert">
          受付結果が不明です。再送せず履歴を確認してください。操作番号 {pending?.requestId}{' '}
          <button onClick={inspect}>履歴を照会</button>
        </div>
      ) : (
        pending && (
          <div className="panel">
            <label>
              メールの確認コード（5分有効）
              <input
                autoComplete="one-time-code"
                inputMode="numeric"
                maxLength={8}
                value={code}
                onChange={(e) => enter(e.target.value)}
              />
            </label>
            <div className="line">
              <button
                onClick={() => {
                  hold(undefined);
                  enter('');
                }}
              >
                戻る
              </button>
              <button className="primary" disabled={code.length !== 8} onClick={() => request(pending, true)}>
                本人確認して確定
              </button>
            </div>
          </div>
        )
      )}
      <fieldset disabled={!!pending}>
        <div className="split">
          <section>
            <div className="panel">
              {writing ? (
                <form
                  onSubmit={(e) => {
                    e.preventDefault();
                    request({
                      action: c ? 'RESUBMIT' : 'SUBMIT',
                      submission: input,
                    });
                  }}
                >
                  <h2>{c ? '申請内容を修正' : '新規申請'}</h2>
                  {c && (
                    <p className="warning">
                      差戻し理由
                      {c.history.filter((e) => e.message === '差し戻しました').at(-1)?.comment}
                    </p>
                  )}
                  {target && <Snapshot target={target} />}
                  <label>
                    件名
                    <input
                      required
                      maxLength={160}
                      value={input.title}
                      onChange={(e) => set({ ...input, title: e.target.value })}
                    />
                  </label>
                  <Affiliation
                    home={home}
                    id={me.id}
                    value={input.current}
                    set={(current) => set({ ...input, current })}
                  />
                  <Toggle
                    value={input.high}
                    label="影響が大きい申請"
                    set={(high) => set({ ...input, high })}
                  />
                  {flow.fields.map((f) => {
                    const required = f.required === 'ALWAYS' || (f.required === 'HIGH' && input.high);
                    return (
                      <label key={f.key}>
                        {f.label} ・ {required ? '必須' : conditions[f.required]}
                        <textarea
                          maxLength={3000}
                          required={required}
                          value={input.answers[f.key] || ''}
                          onChange={(e) =>
                            set({
                              ...input,
                              answers: {
                                ...input.answers,
                                [f.key]: e.target.value,
                              },
                            })
                          }
                        />
                      </label>
                    );
                  })}
                  <button className="primary" type="submit">
                    <Send />
                    {c ? '再申請する' : '申請する'}
                  </button>
                </form>
              ) : (
                latest &&
                c && (
                  <>
                    <h2>{latest.input.title}</h2>
                    <p>
                      {person(home, c.applicant)} ・ 第{latest.round}版 ・{' '}
                      {latest.input.high ? '影響大' : '通常'}
                      {latest.input.current &&
                        home.directory.people[c.applicant]?.memberships.find(
                          (m) => m.org === latest.input.current,
                        )?.name}
                    </p>
                    {target && (
                      <>
                        <Snapshot target={target} />
                        {flow.operation === 'promarker.publish' && (
                          <Changes tenant={me.tenant} id={c.id} p={target} />
                        )}
                      </>
                    )}
                    {flow.fields.map((f) => (
                      <div key={f.key} className="row">
                        <b>{f.label}</b>
                        <span>{latest.input.answers[f.key] || '未入力'}</span>
                      </div>
                    ))}
                  </>
                )
              )}
              {view?.assigned && step && (
                <>
                  <h3>{step.name}</h3>
                  <label>
                    コメント{approval ? '（差戻し・否決の場合は必須）' : ''}
                    <textarea maxLength={1000} value={comment} onChange={(e) => note(e.target.value)} />
                  </label>
                  {approval && flow.checkOn && (
                    <label className="line">
                      <input type="checkbox" checked={checked} onChange={(e) => tick(e.target.checked)} />
                      {flow.checkLabel}（必須）
                    </label>
                  )}
                  <div className="line">
                    {approval && (
                      <>
                        <button
                          disabled={!comment.trim()}
                          onClick={() => request({ action: 'RETURN', comment })}
                        >
                          差戻し
                        </button>
                        <button
                          disabled={!comment.trim()}
                          onClick={() => request({ action: 'DENY', comment })}
                        >
                          否決
                        </button>
                      </>
                    )}
                    <i />
                    <button
                      className="primary"
                      disabled={approval && flow.checkOn && !checked}
                      onClick={() =>
                        request({
                          action: approval ? 'APPROVE' : 'CONFIRM',
                          checked,
                          comment,
                        })
                      }
                    >
                      <Check />
                      {approval ? '承認する' : '確認する'}
                    </button>
                  </div>
                </>
              )}
              {c && mine && ['PENDING', 'RETURNED'].includes(c.status) && (
                <button
                  onClick={() => {
                    if (window.confirm('この申請を取り消しますか？')) request({ action: 'CANCEL' });
                  }}
                >
                  申請を取り消す
                </button>
              )}
              {c?.notices.map(
                (n, i) =>
                  n.user === me.id &&
                  !n.read && (
                    <button key={i} onClick={() => request({ action: 'READ', notice: i })}>
                      第{n.round}版の回覧を既読にする
                    </button>
                  ),
              )}
              {c?.executionId && (
                <>
                  <h3>承認後の業務処理</h3>
                  <p>{view?.next}</p>
                  {c.job !== 'SUCCEEDED' && <p>{c.result}</p>}
                  <small>
                    実行ID {c.executionId} ・ {c.attempts} 回
                  </small>
                  {me.manager && c.job === 'FAILED' && (
                    <button onClick={() => request({ action: 'RETRY' })}>業務処理だけを再試行</button>
                  )}
                  {me.manager && c.job === 'UNKNOWN' && (
                    <button onClick={() => request({ action: 'QUERY' })}>実行結果を照会</button>
                  )}
                </>
              )}
            </div>
            {c && (
              <div className="panel">
                <h2>案件履歴</h2>
                {[...c.history].reverse().map((e, i) => (
                  <article key={i}>
                    <small>
                      {date(e.at)} ・ {person(home, e.actor)} ・ 第{e.round}版
                    </small>
                    <b>{e.message}</b>
                    <p>
                      {e.target} {e.next}
                    </p>
                    {e.check && <p>確認済み {e.check}</p>}
                    {e.comment && <blockquote>{e.comment}</blockquote>}
                  </article>
                ))}
                {c.revisions.slice(0, -1).map((r) => (
                  <details key={r.round}>
                    <summary>第{r.round}版の申請内容</summary>
                    <p>
                      {r.target.label} ・ {r.input.title}
                    </p>
                    {r.input.resource && <Snapshot target={r.input.resource} />}
                    {flow.fields.map((f) => (
                      <p key={f.key}>
                        {f.label} {r.input.answers[f.key]}
                      </p>
                    ))}
                  </details>
                ))}
              </div>
            )}
          </section>
          <aside>
            <h2>処理経路</h2>
            <p>{view?.next || '申請時に処理者を確定します'}</p>
            {flow.steps.map((s, i) => {
              const r = latest?.route[i];
              return (
                <article key={i} className={c?.step === i && c.status === 'PENDING' ? 'active' : ''}>
                  <b>
                    {i + 1} {s.name}
                  </b>
                  <small>
                    {kinds[s.kind]} ・ {s.kind === 'NOTICE' ? '配信のみ' : s.all ? '全員' : 'いずれか1名'}
                    {s.highOnly ? ' ・ 影響大のみ' : ''}
                  </small>
                  {r &&
                    (r.skipped
                      ? '対象外'
                      : r.people.map((u) => (
                          <p key={u}>
                            {person(home, u)}{' '}
                            {s.kind === 'NOTICE'
                              ? c?.notices.find(
                                  (n) => n.round === latest?.round && n.step === i && n.user === u,
                                )?.read
                                ? '既読'
                                : ''
                              : c?.history.some(
                                    (e) =>
                                      e.round === latest?.round &&
                                      e.step === i &&
                                      e.actor === u &&
                                      ['承認しました', '確認しました'].includes(e.message),
                                  )
                                ? '完了'
                                : ''}
                          </p>
                        )))}
                </article>
              );
            })}
          </aside>
        </div>
      </fieldset>
    </>
  );
}
