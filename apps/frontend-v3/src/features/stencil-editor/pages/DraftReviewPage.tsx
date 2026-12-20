import { useEffect, useState, useMemo, useRef } from 'react';
import { Link, useSearchParams, useBlocker, useBeforeUnload } from 'react-router-dom';
import { api as workflowApi } from '@/features/workflow/model';
import { ArrowLeft, RefreshCw } from 'lucide-react';
import { useAuthStore } from '@/stores/authStore';
import { CodeWorkspace } from '../components/CodeWorkspace';
import { StencilManageDialog } from '../components/StencilManageDialog';
import { PreviewPanel } from '../components/PreviewPanel';
import { loadStencil } from '../api/stencil-editor-api';
import type { StencilConfig } from '../types';
import { WorkInputs } from '../components/WorkInputs';
import { AudiencePanel } from '../components/AudiencePanel';
import { VersionChanges } from '../components/VersionChanges';
import { review, type Detail, type Entry, type Target } from '../api/draftReviews';
import {
  nextSerial,
  checkHeader,
  settingsOf,
  settingsPath,
  createWork,
  withSerial,
  type Files,
  type Versions,
  type Work,
  type WorkKey,
} from '../api/work';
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
  from?: string;
  data: Versions;
  go: Navigate;
};

function Panel({ tenant, target, work, data, from, go: move }: Selected) {
  const [params, setParams] = useSearchParams();
  const [manage, settings] = useState(params.get('settings') === '1');
  function closeSettings() {
    settings(false);
    if (params.has('settings')) {
      const next = new URLSearchParams(params);
      next.delete('settings');
      internal.current = true;
      try {
        setParams(next, { replace: true });
      } finally {
        internal.current = false;
      }
    }
  }
  const [preview, showPreview] = useState(false);
  const internal = useRef(false);
  const go: Navigate = (query, notice) => {
    internal.current = true;
    try {
      move(query, notice);
    } finally {
      internal.current = false;
    }
  };
  const { scope, id } = target;
  const dest = data.destinations.find((d) => d.scope === scope);
  const [loaded, set] = useState<Loaded>();
  const savedKey = loaded?.work?.key ?? work;
  const serial = savedKey?.serial ?? target.serial;
  const [saved, mark] = useState('');
  const [tab, show] = useState(work ? '編集' : '変更内容');
  const [files, edit] = useState<Files>({});
  const [revision, number] = useState(serial);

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
      work && from && !work.version
        ? loadStencil(id, from).then((source) => {
            const files = Object.fromEntries(source.files.map((f) => [f.path, f.content]));
            if (Object.keys(files).length !== source.files.length)
              throw Error('ファイル名が重複しています。');
            return { key: work, files: withSerial(files, work.serial) };
          })
        : work
          ? review<Work>(tenant, '/work', work)
          : undefined,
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
  }, [tenant, scope, id, baseline, work, from]);
  const entry = loaded?.detail?.entry;
  const active = entry?.active ?? null;
  const original = loaded?.work?.files;
  const dirty =
    !!original &&
    (revision !== serial ||
      Object.keys(files).length !== Object.keys(original).length ||
      Object.keys(files).some((k) => files[k] !== original[k]));
  const unsaved = !!work && !savedKey?.version;
  const yaml = files[settingsPath] ?? '';
  const config = useMemo(() => settingsOf({ [settingsPath]: yaml }), [yaml]);
  const mismatch = !!work && config && (config.id !== id || config.serial !== revision);
  const item: StencilConfig = {
    id,
    serial: revision,
    name: typeof config?.name === 'string' ? config.name : id,
    categoryId: typeof config?.categoryId === 'string' ? config.categoryId : id.slice(0, id.lastIndexOf('/')),
    categoryName: typeof config?.categoryName === 'string' ? config.categoryName : '',
    lastUpdate: '',
    lastUpdateUser: '',
    description: typeof config?.description === 'string' ? config.description : '',
    useCase: typeof config?.useCase === 'string' ? config.useCase : '',
    tags: Array.isArray(config?.tags) ? config.tags.filter((t) => typeof t === 'string') : [],
    icon: typeof config?.icon === 'string' ? config.icon : 'code',
  };
  const leave = () => !busy && (!dirty || window.confirm('未保存の変更を破棄しますか？'));
  useBlocker(() => !internal.current && !leave());
  useBeforeUnload((event) => {
    if (dirty || busy) {
      event.preventDefault();
      event.returnValue = true;
    }
  });
  function modify(next: Files) {
    edit(next);
    result(undefined);
    mark('');
    fail('');
    block(false);
  }
  function setRevision(value: string) {
    number(value);
    result(undefined);
    mark('');
    fail('');
    if (/^[0-9]{6}[A-Z]$/.test(value) && config) {
      try {
        modify(withSerial(files, value));
      } catch (e) {
        fail(message(e));
      }
    }
  }

  const status = work ? '編集中' : entry ? stateOf(entry) : '取得中';
  const ownWork = data.work.find((k) => k.id === id);
  const isActive = active === serial && !work;
  const canPublish = !!entry && !work && !isActive && dest?.workflow === 'OFF' && dest.publisher;
  const needsApproval = !!entry && !work && !isActive && dest?.workflow === 'ON' && dest.publisher;
  const [connection, setConnection] = useState<'loading' | 'ready' | 'missing' | 'failed'>('loading');
  const [attempt, retry] = useState(0);
  useEffect(() => {
    if (!needsApproval) return;
    let live = true;
    workflowApi<{ connected: boolean }>(tenant, '/bindings/promarker.publish')
      .then(({ connected }) => {
        if (live) setConnection(connected === true ? 'ready' : 'missing');
      })
      .catch(() => {
        if (live) setConnection('failed');
      });
    return () => {
      live = false;
    };
  }, [tenant, needsApproval, attempt]);
  function retryConnection() {
    setConnection('loading');
    retry((v) => v + 1);
  }
  const requiresAdmin = dest?.publisher && (!dest.workflow || (needsApproval && connection === 'missing'));
  const reason = !dest?.publisher
    ? '公開権限がありません。'
    : dest.workflow !== 'ON'
      ? '公開方法が未設定です。管理者に設定を依頼してください。'
      : connection === 'loading'
        ? '承認先を確認中…'
        : connection === 'failed'
          ? '承認先を確認できませんでした。'
          : '承認先が未接続です。管理者にフローの接続を依頼してください。';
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
  async function persist(source: Files) {
    if (!/^[0-9]{6}[A-Z]$/.test(revision)) throw Error('版番号は数字6桁と英大文字1文字で指定してください。');
    checkHeader(source, id, revision);
    const key = await review<WorkKey>(tenant, '/save', {
      key: { ...savedKey, serial: revision },
      files: source,
    });
    set({ ...loaded, work: { key, files: source } });
    edit(source);
    mark(key.serial + ' の作業版を保存しました');
    block(false);
    result(undefined);
  }
  function save() {
    void act('保存中', () => persist(files));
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
    if (leave()) go(query);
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
      {manage && work && config && (
        <StencilManageDialog
          item={{ ...item, latestSerial: revision, versionCount: 1 }}
          categories={[{ id: item.categoryId, name: item.categoryName, stencilCount: 1 }]}
          draft={{
            files,
            save: async (next) => {
              start('保存中');
              try {
                await persist(next);
              } finally {
                start('');
              }
            },
          }}
          onClose={closeSettings}
          onSaved={closeSettings}
        />
      )}
      {preview && (
        <PreviewPanel
          config={item}
          yamlContent={files[settingsPath] ?? ''}
          templateContents={Object.fromEntries(Object.entries(files).filter(([p]) => p.endsWith('.ftl')))}
          onClose={() => showPreview(false)}
        />
      )}
      <div className="rv-actions">
        <button className="pm-btn" disabled={!!busy} onClick={() => change({})}>
          一覧へ戻る
        </button>
        <h2>{id}</h2>
        {work && (
          <button
            className="pm-btn"
            disabled={!config || !!busy || !!mismatch}
            onClick={() => settings(true)}
          >
            設定
          </button>
        )}
        <button className="pm-btn" disabled={!!busy} onClick={() => showPreview(true)}>
          プレビュー
        </button>
        {saved && !dirty && (
          <span className="rv-saved" role="status">
            {saved}
          </span>
        )}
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
                change(
                  work
                    ? { work: id, scope: e.target.value, ...(unsaved && from ? { from } : {}) }
                    : { id, serial, scope: e.target.value },
                )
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
              [work ? '作業版' : '対象版', work ? revision || '未入力' : serial],
              ['状態', dirty || unsaved ? '未保存' : status],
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
                  {i === n && (work ? ' · 編集者' : requiresAdmin ? ' · 管理者' : ' · 公開担当')}
                </li>
              );
            })}
          </ol>
          {work ? (
            <>
              <button
                className="pm-btn"
                disabled={!!busy || (!dirty && !unsaved) || !!mismatch}
                onClick={save}
              >
                作業版を保存
              </button>
              {!trial ? (
                <button
                  className="pm-btn pm-primary"
                  disabled={!!busy || dirty || unsaved || !!mismatch}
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
                ) : entry && needsApproval && connection === 'ready' ? (
                  !busy &&
                  !blocked && (
                    <Link
                      className="pm-btn pm-primary"
                      to="/workflow"
                      state={{
                        tenant,
                        actor: useAuthStore.getState().user?.userId,
                        operation: 'promarker.publish',
                        resource: {
                          ...entry.target,
                          pin: entry.pin,
                          active: entry.active,
                          event: entry.event,
                        },
                      }}
                    >
                      公開を申請
                    </Link>
                  )
                ) : (
                  <div>
                    <p role="status">{reason}</p>
                    {needsApproval && connection === 'failed' && (
                      <button className="pm-btn" onClick={retryConnection}>
                        再確認
                      </button>
                    )}
                  </div>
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
          <div className="pm-tabs rv-tabs-editor">
            {['変更内容', work ? '編集' : 'ファイル', ...(work ? ['テスト生成'] : []), '履歴・公開先'].map(
              (t) => (
                <button key={t} aria-pressed={tab === t} onClick={() => show(t)}>
                  {t}
                </button>
              ),
            )}
            {work && (
              <label>
                版番号
                <input
                  value={revision}
                  maxLength={7}
                  disabled={!!busy}
                  onChange={(e) => setRevision(e.target.value)}
                />
              </label>
            )}
          </div>
          {work && !/^\d{6}[A-Z]$/.test(revision) ? (
            <div role="alert">版番号は数字6桁と英大文字1字で指定してください。</div>
          ) : (
            mismatch && (
              <div role="alert">
                {config.id !== id ? (
                  'stencil-settings.yml の id を ' + id + ' に戻してください。'
                ) : (
                  <>
                    設定の serial は {String(config.serial ?? '未設定')} です。{' '}
                    <button
                      className="pm-btn"
                      disabled={!!busy || !/^\d{6}[A-Z]$/.test(revision)}
                      onClick={() => setRevision(revision)}
                    >
                      設定を {revision} に合わせる
                    </button>
                  </>
                )}
              </div>
            )
          )}
          {tab === '変更内容' && (
            <VersionChanges
              before={loaded.detail?.current ?? {}}
              after={files}
              from={active ?? '未公開'}
              to={revision}
            />
          )}
          <CodeWorkspace
            active={tab === '編集' || tab === 'ファイル'}
            files={files}
            baseline={original ?? files}
            dirty={(dirty || unsaved) && !mismatch}
            warning={
              error ||
              (mismatch
                ? config.id !== id
                  ? '設定の id を ' + id + ' に戻してください。'
                  : '設定の serial を ' + revision + ' に合わせてください。'
                : undefined)
            }
            readOnly={!work}
            busy={!!busy}
            change={modify}
            save={save}
          />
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
              {(dirty || unsaved) && <p>先に作業版を保存してください。</p>}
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
  const workId = params.get('work');
  const source = params.get('from') ?? undefined;
  const item = useMemo(
    () =>
      data?.work.find((k) => k.id === workId) ??
      (workId && source && data?.editable
        ? { id: workId, serial: nextSerial(source), version: null }
        : undefined),
    [data, workId, source],
  );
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
          from={source}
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
          {workId && !item && <p role="alert">作業版が見つかりません。確定版と履歴を確認してください。</p>}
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
