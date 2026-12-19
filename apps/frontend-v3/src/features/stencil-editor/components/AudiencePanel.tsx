import { useEffect, useState } from 'react';
import { review } from '../api/draftReviews';
import type { Versions } from '../api/work';

const labels = { NONE: '許可なし', READ: '閲覧のみ', GENERATE: '閲覧・生成' };
type Permission = keyof typeof labels;
type Target = { recipient: string; client: string | null };
type Grant = Target & { access: Permission };
type Log = Target & { actor: string; previous: Permission; requested: Permission; at: string; event: string };
type Data = {
  actor: string;
  client: string;
  members: { id: string; name: string | null }[];
  snapshot: { event: string; grants: Grant[]; history: Log[] };
};
type Props = {
  tenant: string;
  scope: string;
  versions: Versions;
  navigate: (query: Record<string, string>, notice?: string) => void;
};
const channel = (client: string | null) => (client === null ? 'Web' : 'MCP · ' + client);
const same = (a: Target, b: Target) => a.recipient === b.recipient && a.client === b.client;

export function AudiencePanel({ tenant, scope, versions, navigate }: Props) {
  const [data, set] = useState<Data>();
  const [error, fail] = useState('');
  const [busy, start] = useState(false);
  const [target, select] = useState<Target>({ recipient: '', client: null });
  const [requested, choose] = useState<Permission>('READ');
  const [query, filter] = useState('');
  const allowed = versions.managed?.includes(scope);
  useEffect(() => {
    if (!allowed) return;
    let active = true;
    review<Data>(tenant, '/access?' + new URLSearchParams({ scope }))
      .then((d) => {
        if (active) set(d);
      })
      .catch(() => {
        if (active) fail('利用権限を取得できません。担当範囲を確認して再読み込みしてください。');
      });
    return () => {
      active = false;
    };
  }, [tenant, scope, allowed]);
  const close = (
    <button className="pm-btn" disabled={busy} onClick={() => navigate({})}>
      一覧へ戻る
    </button>
  );
  if (!allowed)
    return (
      <>
        {close}
        <p role="alert">この公開先の管理権限がありません。</p>
      </>
    );
  if (error)
    return (
      <div className="rv-actions">
        {close}
        <p role="alert">{error}</p>
        <button className="pm-btn" onClick={() => navigate({ access: scope })}>
          再読み込み
        </button>
      </div>
    );
  if (!data) return <p role="status">利用権限を取得中…</p>;
  const {
    members,
    client,
    actor,
    snapshot: { grants, history, event },
  } = data;
  const name = (id: string) => {
    const display = members.find((m) => m.id === id)?.name;
    return display && display !== id ? display + '（' + id + '）' : id;
  };
  const current = grants.find((g) => same(g, target))?.access ?? 'NONE';
  const canGrant =
    members.some((m) => m.id === target.recipient) && (target.client === null || target.client === client);
  const valid =
    !!target.recipient &&
    actor !== target.recipient &&
    (canGrant || requested === 'NONE') &&
    requested !== current;
  const live = versions.live.filter((l) => l.scope === scope);
  function edit(next: Target) {
    select({ recipient: next.recipient, client: next.client });
    choose(grants.find((g) => same(g, next))?.access ?? 'READ');
  }
  async function apply() {
    if (!valid || busy) return;
    const summary = scope + ' の ' + name(target.recipient) + ' · ' + channel(target.client);
    if (
      !window.confirm(
        summary +
          ' を「' +
          labels[current] +
          '」から「' +
          labels[requested] +
          '」に変更しますか？\nこの公開先の公開済みの版と今後の公開版に適用されます。',
      )
    )
      return;
    start(true);
    try {
      await review(tenant, '/access', { ...target, scope, expected: current, requested, event });
      navigate({ access: scope }, summary + ' を「' + labels[requested] + '」に変更しました');
    } catch {
      fail('変更結果を確認できません。再読み込みして、最新の権限・所属と変更履歴を確認してください。');
    } finally {
      start(false);
    }
  }
  const matches = grants.filter((g) =>
    (name(g.recipient) + ' ' + channel(g.client)).toLowerCase().includes(query.trim().toLowerCase()),
  );
  return (
    <>
      <div className="rv-actions">
        {close}
        <h2>公開先の利用権限</h2>
        <button disabled={busy} className="pm-btn" onClick={() => navigate({ access: scope })}>
          再読み込み
        </button>
      </div>
      <div className="rv-grid rv-access">
        <aside>
          <label>
            公開先
            <select disabled={busy} value={scope} onChange={(e) => navigate({ access: e.target.value })}>
              {versions.managed?.map((s) => (
                <option key={s}>{s}</option>
              ))}
            </select>
          </label>
          <details>
            <summary>公開中 {live.length} 件</summary>
            {live.map((l) => (
              <p key={l.id}>
                {l.id}
                {'　'}
                {l.serial}
              </p>
            ))}
          </details>
          <label>
            利用者
            <select
              disabled={busy}
              value={target.recipient}
              onChange={(e) => edit({ recipient: e.target.value, client: target.client })}
            >
              <option value="">利用者を選択</option>
              {target.recipient && !members.some((m) => m.id === target.recipient) && (
                <option value={target.recipient}>{target.recipient}（所属なし）</option>
              )}
              {members
                .filter((m) => m.id !== actor)
                .map((m) => (
                  <option value={m.id} key={m.id}>
                    {name(m.id)}
                  </option>
                ))}
            </select>
          </label>
          <label>
            利用経路
            <select
              disabled={busy}
              value={target.client ?? ''}
              onChange={(e) => edit({ recipient: target.recipient, client: e.target.value || null })}
            >
              <option value="">Web</option>
              <option value={client}>{channel(client)}</option>
              {target.client && target.client !== client && (
                <option value={target.client}>{channel(target.client)}</option>
              )}
            </select>
          </label>
          {target.recipient && (
            <p>
              現在{'　'}
              {labels[current]}
            </p>
          )}
          <label>
            変更後の権限
            <select
              disabled={busy || !target.recipient}
              value={requested}
              onChange={(e) => choose(e.target.value as Permission)}
            >
              {(Object.keys(labels) as Permission[]).map((k) => (
                <option key={k} value={k} disabled={k === 'NONE' ? current === 'NONE' : !canGrant}>
                  {k === 'NONE' ? '許可を取り消す' : labels[k]}
                </option>
              ))}
            </select>
          </label>
          <button className="pm-btn pm-primary" disabled={busy || !valid} onClick={apply}>
            {busy
              ? '更新中…'
              : current === 'NONE'
                ? '権限を追加'
                : requested === 'NONE'
                  ? '許可を取り消す'
                  : '権限を変更'}
          </button>
        </aside>
        <article>
          <div className="rv-actions">
            <h2>
              {scope}
              {'　'}
              {grants.length} 件
            </h2>
          </div>
          <input
            type="search"
            aria-label="利用者と経路を検索"
            placeholder="利用者名・ID・利用経路"
            value={query}
            onChange={(e) => filter(e.target.value)}
          />
          {matches.map((g) => (
            <div
              key={JSON.stringify([g.recipient, g.client])}
              className="rv-member"
              data-selected={same(g, target)}
            >
              <div>
                <strong>{name(g.recipient)}</strong>
                <p>{channel(g.client)}</p>
              </div>
              <b>{labels[g.access]}</b>
              {g.recipient === actor ? (
                <span>自分</span>
              ) : (
                <button className="pm-btn" disabled={busy} onClick={() => edit(g)}>
                  変更
                </button>
              )}
            </div>
          ))}
          {!matches.length && <p>{query ? '該当する許可はありません。' : '利用許可はありません。'}</p>}
          <h2>変更履歴</h2>
          {!history.length && <p>変更履歴はありません。</p>}
          {history.map((h) => (
            <div className="rv-member" key={h.event}>
              <div>
                <strong>
                  {name(h.recipient)} · {channel(h.client)}
                </strong>
                <p>
                  {new Date(h.at).toLocaleString('ja-JP')}
                  {'　'}担当 {name(h.actor)}
                </p>
              </div>
              <span>
                {labels[h.previous]} → {labels[h.requested]}
              </span>
            </div>
          ))}
        </article>
      </div>
    </>
  );
}
