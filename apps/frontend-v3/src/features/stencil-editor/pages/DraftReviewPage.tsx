import { useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { ArrowLeft, RefreshCw } from 'lucide-react';
import { useAuthStore } from '@/stores/authStore';
import { WorkFiles } from '../components/WorkFiles';
import { WorkInputs } from '../components/WorkInputs';
import { AudiencePanel } from '../components/AudiencePanel';
import { VersionChanges } from '../components/VersionChanges';
import { review, type Detail, type Entry, type Target } from '../api/draftReviews';
import { createWork, withSerial, type Files, type Versions, type Work, type WorkKey } from '../api/work';
import '@/features/promarker/workspace.css';
import './draftReview.css';

const operations: Record<string, string> = {
  approve: '承認',
  publish: '公開',
  rollback: '復帰',
  retire: '廃止',
};
const stateOf = (e: Entry) =>
  e.active === e.target.serial ? '公開中' : e.published ? '公開履歴あり' : e.active ? '確定済み' : '未公開';
const message = (e: unknown) =>
  e instanceof Error && !(e instanceof TypeError || e instanceof SyntaxError)
    ? e.message
    : '通信結果を確認できません。一覧を更新してください。';
type Trial = { outputs: Files; output: string };
type Loaded = { work?: Work; detail?: Detail };
type Navigate = (query: Record<string, string>, notice?: string) => void;
type Selected = {
  tenant: string;
  target: Target;
  work?: WorkKey;
  data: Versions;
  go: Navigate;
};

function Panel({ tenant, target, work, data, go }: Selected) {
  const { scope, id } = target;
  const dest = data.destinations.find((d) => d.scope === scope);
  const [loaded, set] = useState<Loaded>();
  const savedKey = loaded?.work?.key ?? work;
  const serial = savedKey?.serial ?? target.serial;
  const [saved, mark] = useState('');
  const [tab, show] = useState('変更内容');
  const [files, edit] = useState<Files>({});
  const [revision, number] = useState(serial);
  const [path, select] = useState('stencil-settings.yml');
  const [inputs, input] = useState('{}');
  const [trial, result] = useState<Trial>();
  const [error, fail] = useState('');
  const [busy, start] = useState('');
  const [blocked, block] = useState(false);
  const current = data.live.find((e) => e.id === id && e.scope === scope);
  const baseline = work ? current?.serial : serial;
  useEffect(() => {
    let live = true;
    Promise.all([
      work ? review<Work>(tenant, '/work', work) : undefined,
      baseline ? review<Detail>(tenant, '/detail', { scope, id, serial: baseline }) : undefined,
    ])
      .then(([copy, detail]) => {
        if (!live) return;
        set({ work: copy, detail });
        edit(copy?.files ?? detail?.draft ?? {});
      })
      .catch((e) => {
        if (live) fail(message(e));
      });
    return () => {
      live = false;
    };
  }, [tenant, scope, id, baseline, work]);
  const entry = loaded?.detail?.entry;
  const active = entry?.active ?? null;
  const dirty = !!work && (revision !== serial || files !== loaded?.work?.files);
  const status = work ? '編集中' : entry ? stateOf(entry) : '取得中';
  const ownWork = data.work.find((k) => k.id === id);
  const isActive = active === serial && !work;
  const canPublish = !!entry && !work && !isActive && dest?.workflow === 'OFF' && dest.publisher;
  const reason = !dest?.publisher
    ? '公開権限がありません。'
    : dest.workflow === 'ON'
      ? '承認先が未接続です。管理者に接続を依頼してください。'
      : dest.workflow !== 'OFF'
        ? '公開方法が未設定です。管理者に設定を依頼してください。'
        : '';
  async function act(op: string, action: () => Promise<void>) {
    if (busy) return;
    start(op);
    fail('');
    try {
      await action();
    } catch (e) {
      fail(message(e));
      if (op === '確定中') result(undefined);
      if (op === '公開中' || op === '確定中') block(true);
    } finally {
      start('');
    }
  }
  function save() {
    void act('保存中', async () => {
      if (!/^[0-9]{6}[A-Z]$/.test(revision))
        throw Error('版番号は数字6桁と英大文字1文字で指定してください。');
      const source = revision === serial ? files : withSerial(files, revision);
      const key = await review<WorkKey>(tenant, '/save', {
        key: { ...savedKey, serial: revision },
        files: source,
      });
      set({ ...loaded, work: { key, files: source } });
      edit(source);
      mark(key.serial + ' の作業版を保存しました');
      block(false);
      result(undefined);
    });
  }
  function run(confirm: boolean) {
    if (confirm && !window.confirm(id + ' ' + serial + ' を確定しますか？')) return;
    void act(confirm ? '確定中' : 'テスト生成中', async () => {
      let values;
      try {
        values = JSON.parse(inputs);
        if (!values || typeof values !== 'object' || Array.isArray(values)) throw Error();
      } catch {
        throw Error('テスト入力は JSON オブジェクトで指定してください。');
      }
      if (confirm) {
        await review(tenant, '/confirm', {
          key: savedKey,
          inputs: values,
          output: trial?.output,
        });
        go({ id, scope, serial }, serial + ' を確定しました');
      } else {
        block(false);
        result(undefined);
        result(await review<Trial>(tenant, '/test', { key: savedKey, inputs: values }));
      }
    });
  }
  function publish() {
    if (
      !entry ||
      !canPublish ||
      !window.confirm(id + ' ' + serial + ' を ' + scope + ' に今すぐ公開しますか？')
    )
      return;
    void act('公開中', async () => {
      await review(tenant, '/publish', {
        target,
        pin: entry.pin,
        active,
        event: entry.event,
      });
      go({ id, scope, serial }, serial + ' を ' + scope + ' に公開しました');
    });
  }
  function change(query: Record<string, string>) {
    if (!dirty || window.confirm('未保存の変更を破棄しますか？')) go(query);
  }
  if (!dest || (!loaded && error))
    return (
      <>
        <p role="alert">{error || '公開先の担当権限を確認してください。'}</p>
        <button className="pm-btn" onClick={() => go({})}>
          一覧へ戻る
        </button>
      </>
    );
  if (!loaded) return <p role="status">詳細を取得中…</p>;
  return (
    <>
      {saved && !dirty && (
        <p className="rv-note" role="status">
          {saved}
        </p>
      )}
      <div className="rv-actions">
        <button className="pm-btn" disabled={!!busy} onClick={() => change({})}>
          一覧へ戻る
        </button>
        <h2>{id}</h2>
      </div>
      <div className="rv-grid">
        <aside>
          <label>
            公開先
            <select
              aria-label="公開先"
              disabled={!!busy}
              value={scope}
              onChange={(e) =>
                change(work ? { work: id, scope: e.target.value } : { id, serial, scope: e.target.value })
              }
            >
              {data.destinations.map((d) => (
                <option key={d.scope}>{d.scope}</option>
              ))}
            </select>
          </label>
          <dl>
            {[
              ['公開版', active ?? '未公開'],
              [work ? '作業版' : '対象版', serial],
              ['状態', dirty ? '未保存' : status],
              ['ワークフロー', dest.workflow ?? '未設定'],
              ['作成者', work ? '自分' : entry?.author],
            ].map(([label, value]) => (
              <div key={label}>
                <dt>{label}</dt>
                <dd>{value}</dd>
              </div>
            ))}
          </dl>
          <ol>
            {['作業版', '版の確定', '公開'].map((step, i) => {
              const n = work ? (trial ? 1 : 0) : isActive ? 3 : 2;
              return (
                <li key={step} aria-current={i === n ? 'step' : undefined}>
                  {i < n ? '✓' : i === n ? '●' : '○'}
                  {'　'}
                  {step}
                  {i === n && (work ? ' · 編集者' : reason && dest.publisher ? ' · 管理者' : ' · 公開担当')}
                </li>
              );
            })}
          </ol>
          {work ? (
            <>
              <button className="pm-btn" disabled={!!busy || !dirty} onClick={save}>
                作業版を保存
              </button>
              {!trial ? (
                <button
                  className="pm-btn pm-primary"
                  disabled={!!busy || dirty}
                  onClick={() => (tab === 'テスト生成' ? run(false) : show('テスト生成'))}
                >
                  {tab === 'テスト生成' ? 'テストを実行' : 'テスト入力へ'}
                </button>
              ) : (
                <button
                  className="pm-btn pm-primary"
                  disabled={!!busy || dirty || blocked}
                  onClick={() => run(true)}
                >
                  版を確定
                </button>
              )}
            </>
          ) : (
            <>
              {!isActive &&
                (canPublish ? (
                  <button className="pm-btn pm-primary" disabled={!!busy || blocked} onClick={publish}>
                    {entry?.published ? 'この版に戻す' : '直接公開'}
                  </button>
                ) : (
                  <p>{reason}</p>
                ))}
              {data.editable && (
                <button
                  className="pm-btn"
                  disabled={!!busy}
                  onClick={() =>
                    void act('作業版を取得中', async () => {
                      if (!ownWork) await createWork(tenant, id, files, serial);
                      go({ work: id, scope });
                    })
                  }
                >
                  {ownWork ? '作業版を開く' : 'この版から編集'}
                </button>
              )}
            </>
          )}
          {busy && <p role="status">{busy}…</p>}
          {error && <p role="alert">{error}</p>}
          {blocked && (
            <button className="pm-btn" onClick={() => go({})}>
              一覧を更新
            </button>
          )}
        </aside>
        <article>
          <div className="pm-tabs">
            {['変更内容', work ? '編集' : 'ファイル', ...(work ? ['テスト生成'] : []), '履歴・公開先'].map(
              (t) => (
                <button key={t} aria-pressed={tab === t} onClick={() => show(t)}>
                  {t}
                </button>
              ),
            )}
          </div>
          {tab === '変更内容' && (
            <VersionChanges
              before={loaded.detail?.current ?? {}}
              after={files}
              from={active ?? '未公開'}
              to={revision}
            />
          )}
          {(tab === '編集' || tab === 'ファイル') && (
            <>
              {work && (
                <label>
                  版番号
                  <input
                    value={revision}
                    disabled={!!busy}
                    onChange={(e) => {
                      number(e.target.value);
                      result(undefined);
                    }}
                  />
                </label>
              )}
              <label>
                ファイル
                <select value={path} onChange={(e) => select(e.target.value)}>
                  {Object.keys(files).map((f) => (
                    <option key={f}>{f}</option>
                  ))}
                </select>
              </label>
              {work && (
                <WorkFiles
                  key={path}
                  files={files}
                  path={path}
                  busy={!!busy}
                  update={(next, file) => {
                    edit(next);
                    select(file);
                    result(undefined);
                  }}
                />
              )}
              <textarea
                aria-label={path}
                rows={20}
                spellCheck={false}
                readOnly={!work || !!busy}
                value={files[path] ?? ''}
                onChange={(e) => {
                  edit({ ...files, [path]: e.target.value });
                  result(undefined);
                }}
              />
            </>
          )}
          {tab === 'テスト生成' && (
            <>
              <WorkInputs
                files={files}
                value={inputs}
                busy={!!busy}
                change={(value) => {
                  input(value);
                  result(undefined);
                }}
              />
              {trial && <h2>生成結果 {Object.keys(trial.outputs).length} 件</h2>}
              {dirty && <p>先に作業版を保存してください。</p>}
              {trial &&
                Object.entries(trial.outputs).map(([name, text]) => (
                  <details open key={name}>
                    <summary>{name}</summary>
                    <pre>{text}</pre>
                  </details>
                ))}
            </>
          )}
          {tab === '履歴・公開先' && (
            <>
              <h2>公開先</h2>
              {data.managed?.includes(scope) && (
                <button className="pm-btn" disabled={!!busy} onClick={() => change({ access: scope })}>
                  公開先の利用権限
                </button>
              )}
              {data.destinations.map((d) => (
                <p key={d.scope}>
                  {d.scope}
                  {'　'}
                  {data.live.find((e) => e.id === id && e.scope === d.scope)?.serial ?? '—'}
                </p>
              ))}
              {!work && entry && (
                <>
                  <h2>確定版</h2>
                  <p>
                    {entry.source}
                    {'　'}
                    {new Date(entry.submitted).toLocaleString('ja-JP')}
                  </p>
                  <code>{entry.pin}</code>
                </>
              )}
              <h2>{scope} の履歴</h2>
              {loaded.detail?.history.length ? (
                loaded.detail.history.map((h, i) => (
                  <p key={i}>
                    {new Date(h.at).toLocaleString('ja-JP')}
                    {'　'}
                    {operations[h.operation]}
                    {'　'}
                    {h.serial}
                    {'　'}
                    {h.actor}
                  </p>
                ))
              ) : (
                <p>履歴はありません。</p>
              )}
            </>
          )}
        </article>
      </div>
    </>
  );
}

function Queue({ tenant }: { tenant: string }) {
  const [params, setParams] = useSearchParams();
  const [notice, notify] = useState('');
  const [page, turn] = useState(0);
  const [version, refresh] = useState(0);
  const [data, set] = useState<Versions>();
  const [error, fail] = useState('');
  useEffect(() => {
    let live = true;
    review<Versions>(tenant, '/versions?page=' + page)
      .then((v) => {
        if (live) set(v);
      })
      .catch((e) => {
        if (live) fail(message(e));
      });
    return () => {
      live = false;
    };
  }, [tenant, page, version]);
  function go(query: Record<string, string>, notice = '', next = page) {
    set(undefined);
    notify(notice);
    fail('');
    setParams(query, { replace: !!notice });
    turn(next);
    refresh((v) => v + 1);
  }
  const access = params.get('access');
  const item = data?.work.find((k) => k.id === params.get('work'));
  const id = item?.id ?? params.get('id');
  const serial = item?.serial ?? params.get('serial');
  const scope = params.get('scope') ?? data?.destinations[0]?.scope;
  return (
    <>
      {notice && (
        <p className="rv-note" role="status">
          {notice}
        </p>
      )}
      {error ? (
        <p role="alert">{error}</p>
      ) : !data ? (
        <p role="status">一覧を取得中…</p>
      ) : access ? (
        <AudiencePanel key={access} scope={access} tenant={tenant} versions={data} navigate={go} />
      ) : id && serial && scope ? (
        <Panel
          key={JSON.stringify([id, serial, scope, item?.version])}
          tenant={tenant}
          target={{ id, serial, scope }}
          work={item}
          data={data}
          go={go}
        />
      ) : (
        <>
          <div className="rv-actions">
            <button className="pm-btn" onClick={() => go({})}>
              <RefreshCw size={14} />
              一覧を更新
            </button>
            {data.managed?.[0] && (
              <button className="pm-btn" onClick={() => go({ access: data.managed![0]! })}>
                公開先の利用権限
              </button>
            )}
          </div>
          <div className="rv-list">
            <div>
              <b>ステンシル</b>
              <b>公開先</b>
              <b>公開版</b>
              <b>作業版</b>
              <b>確定版</b>
              <b>状態</b>
            </div>
            {data.work.flatMap((w) =>
              data.destinations.map((d) => (
                <button key={w.id + ':' + d.scope} onClick={() => go({ work: w.id, scope: d.scope })}>
                  <strong>{w.id}</strong>
                  <span>{d.scope}</span>
                  <span>{data.live.find((l) => l.scope === d.scope && l.id === w.id)?.serial ?? '—'}</span>
                  <span>{w.serial}</span>
                  <span>—</span>
                  <em>編集中</em>
                </button>
              )),
            )}
            {data.entries.map((e) => (
              <button key={JSON.stringify(e.target)} onClick={() => go({ ...e.target })}>
                <strong>{e.target.id}</strong>
                <span>{e.target.scope}</span>
                <span>{e.active ?? '—'}</span>
                <span>{data.work.find((w) => w.id === e.target.id)?.serial ?? '—'}</span>
                <span>{e.target.serial}</span>
                <em>{stateOf(e)}</em>
              </button>
            ))}
            {!data.entries.length && !data.work.length && <p>作業版・確定版はありません。</p>}
          </div>
          {(page > 0 || data.entries.length === 30) && (
            <div className="rv-actions">
              <button className="pm-btn" disabled={!page} onClick={() => go({}, '', page - 1)}>
                前へ
              </button>
              {page + 1}
              <button
                className="pm-btn"
                disabled={data.entries.length < 30}
                onClick={() => go({}, '', page + 1)}
              >
                次へ
              </button>
            </div>
          )}
        </>
      )}
      {error && (
        <button className="pm-btn" onClick={() => go({})}>
          再読み込み
        </button>
      )}
    </>
  );
}

export function DraftReviewPage() {
  const user = useAuthStore((s) => s.user);
  const tenant = useAuthStore((s) => s.currentTenant);
  return (
    <div className="pm pm-admin rv">
      <div className="pm-head">
        <Link className="pm-ico" aria-label="ステンシル管理へ戻る" to="/promarker/stencils">
          <ArrowLeft />
        </Link>
        <h1>
          版管理・公開 <span>{tenant?.displayName}</span>
        </h1>
      </div>
      {user?.roles?.includes('ADMIN') && tenant ? (
        <Queue key={JSON.stringify([tenant.tenantId, user.userId])} tenant={tenant.tenantId} />
      ) : (
        <p role="alert">テナントの選択と管理者権限が必要です。</p>
      )}
    </div>
  );
}
