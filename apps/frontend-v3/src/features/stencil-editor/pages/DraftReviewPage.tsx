import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  ArrowLeft,
  CheckCircle2,
  ChevronLeft,
  ChevronRight,
  History,
  RefreshCw,
  Send,
  ShieldCheck,
} from 'lucide-react';
import { useAuthStore } from '@/stores/authStore';
import { DiffViewer } from '../components/DiffViewer';
import { review, type Detail, type Entry, type Target } from '../api/draftReviews';
import '@/features/promarker/workspace.css';
import './draftReview.css';

const operations: Record<string, string> = {
  approve: '承認',
  publish: '公開',
  rollback: '復帰',
  retire: '廃止',
};
const label = (e: Entry) =>
  e.active === e.target.serial
    ? '公開中'
    : e.published
      ? '公開履歴あり'
      : e.approved
        ? '承認済み'
        : '承認待ち';
const keyOf = (t: Target) => JSON.stringify([t.scope, t.id, t.serial]);
const date = (s: string) =>
  new Date(s).toLocaleString('ja-JP', {
    dateStyle: 'short',
    timeStyle: 'short',
  });
const message = (e: unknown) =>
  e instanceof Error && !(e instanceof TypeError || e instanceof SyntaxError)
    ? e.message
    : '通信結果を確認できません。一覧を更新してください。';

function Changes({ detail }: { detail: Detail }) {
  const { current, draft, entry } = detail;
  const paths = [...new Set([...Object.keys(draft), ...Object.keys(current)])];
  const changed = paths.filter((p) => current[p] !== draft[p]);
  const [path, select] = useState(changed[0] ?? paths[0] ?? '');
  const before = current[path] ?? '';
  const after = draft[path] ?? '';
  const status = (p: string) =>
    !(p in current) ? '追加' : !(p in draft) ? '削除' : current[p] !== draft[p] ? '変更' : '変更なし';
  const large = before.length + after.length > 16000 || (before + after).split('\n').length > 500;
  return (
    <section className="rv-section">
      <h2>
        ファイル差分{' '}
        <small>
          {changed.length} / {paths.length} 件に変更
        </small>
      </h2>
      <select aria-label="比較ファイル" value={path} onChange={(e) => select(e.target.value)}>
        {paths.map((p) => (
          <option key={p} value={p}>
            {status(p)} {p}
          </option>
        ))}
      </select>
      {before === after ? (
        <pre>{after || '空のファイル'}</pre>
      ) : large ? (
        <>
          <h3>公開中</h3>
          <pre>{before}</pre>
          <h3>下書き</h3>
          <pre>{after}</pre>
        </>
      ) : (
        <DiffViewer
          oldValue={before}
          newValue={after}
          oldTitle={entry.active ?? '未公開'}
          newTitle={entry.target.serial}
          splitView={false}
        />
      )}
    </section>
  );
}

function DecisionForm({
  entry,
  tenant,
  done,
}: {
  entry: Entry;
  tenant: string;
  done: (msg: string) => void;
}) {
  const [evidence, setEvidence] = useState('');
  const [checked, check] = useState(false);
  const [busy, setBusy] = useState(false);
  const [sent, setSent] = useState(false);
  const [code, setCode] = useState('');
  const [error, fail] = useState('');
  const { target, pin, active, event } = entry;
  if (!entry.canApprove && !entry.canPublish)
    return (
      <p className="rv-note">
        {entry.published ? '公開履歴のある版です。' : 'この版に対して実行できる操作はありません。'}
      </p>
    );
  const action = entry.canApprove ? 'approve' : 'publish';
  const decision = {
    target,
    pin,
    active: active ?? null,
    event,
    action,
    evidence: evidence.trim(),
  };
  const submit = async () => {
    if (busy) return;
    setBusy(true);
    fail('');
    try {
      if (sent) {
        await review(tenant, '/decide', { decision, code });
        done(target.serial + ' を' + operations[action] + 'しました。');
      } else {
        await review(tenant, '/challenge', decision);
        setSent(true);
      }
    } catch (e) {
      setSent(false);
      setCode('');
      fail(message(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <section className="rv-section rv-action">
      <h2>
        <ShieldCheck size={18} />
        {operations[action]}の確認
      </h2>
      <p>
        {tenant} ／ {target.scope} に対して {target.serial} を{operations[action]}します。
        {entry.canApprove ? '承認後に別途公開操作が必要です。' : '公開すると配布先で利用可能になります。'}
      </p>
      <label>
        検証の証跡
        <input
          value={evidence}
          maxLength={512}
          placeholder="CI の実行 URL または検証記録の番号"
          disabled={busy || sent}
          onChange={(e) => setEvidence(e.target.value)}
        />
      </label>
      <label className="rv-check">
        <input
          type="checkbox"
          checked={checked}
          disabled={busy || sent}
          onChange={(e) => check(e.target.checked)}
        />
        出所・全ファイル・版の指紋・CIの成功を確認しました
      </label>
      {sent && (
        <label>
          メールの確認コード（5分以内に1回）
          <input
            inputMode="numeric"
            autoComplete="one-time-code"
            maxLength={8}
            value={code}
            onChange={(e) => setCode(e.target.value)}
          />
        </label>
      )}
      {error && <p role="alert">{error}</p>}
      <div className="rv-buttons">
        <button
          className="pm-btn pm-primary"
          disabled={busy || !checked || !decision.evidence || (sent && !/^\d{8}$/.test(code))}
          onClick={submit}
        >
          {sent ? <CheckCircle2 size={16} /> : <Send size={16} />}
          {sent ? operations[action] + 'を確定' : '確認コードを送信'}
        </button>
        {sent && (
          <button
            className="pm-btn"
            disabled={busy}
            onClick={() => {
              setCode('');
              setSent(false);
            }}
          >
            入力に戻る
          </button>
        )}
      </div>
    </section>
  );
}

function ReviewPanel({
  tenant,
  target,
  done,
}: {
  tenant: string;
  target: Target;
  done: (msg: string) => void;
}) {
  const [detail, set] = useState<Detail>();
  const [error, fail] = useState('');
  useEffect(() => {
    let live = true;
    review<Detail>(tenant, '/detail', target)
      .then((v) => {
        if (live) set(v);
      })
      .catch((e) => {
        if (live) fail(message(e));
      });
    return () => {
      live = false;
    };
  }, [tenant, target]);
  if (error) return <p role="alert">{error}</p>;
  if (!detail) return <p role="status">差分を取得中…</p>;
  const { entry, history } = detail;
  return (
    <article>
      <header>
        <h2>
          {target.id} <span className="rv-state">{label(entry)}</span>
        </h2>
        <p>
          {target.scope} {entry.active ?? '未公開'} → <strong>{target.serial}</strong>
        </p>
        <small>
          申請者 {entry.author} {date(entry.submitted)}
        </small>
        <dl>
          <dt>出所</dt>
          <dd>{entry.source}</dd>
          <dt>版 SHA-256</dt>
          <dd>{entry.pin}</dd>
        </dl>
        <details>
          <summary>検証時の指紋</summary>
          <dl>
            <dt>リクエスト</dt>
            <dd>{entry.request}</dd>
            <dt>生成結果</dt>
            <dd>{entry.output}</dd>
          </dl>
        </details>
      </header>
      <Changes detail={detail} />
      <section className="rv-section">
        <h2>
          <History size={17} />
          操作履歴 <small>直近50件</small>
        </h2>
        {!history.length && <small>まだ操作はありません。</small>}
        {history.map((h, i) => (
          <div className="rv-event" key={i}>
            <b>
              {operations[h.operation]} {h.serial}
            </b>
            {h.actor} <small>{date(h.at)}</small>
            <p>{h.evidence}</p>
          </div>
        ))}
      </section>
      <DecisionForm tenant={tenant} entry={entry} done={done} />
    </article>
  );
}

function Queue({ tenant }: { tenant: string }) {
  const [page, setPage] = useState(0);
  const [version, refresh] = useState(0);
  const [rows, set] = useState<Entry[]>();
  const [picked, pick] = useState('');
  const [notice, notify] = useState('');
  const [error, fail] = useState('');
  useEffect(() => {
    let live = true;
    review<Entry[]>(tenant, '?page=' + page)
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
  function reload(next = page, message = '') {
    set(undefined);
    fail('');
    notify(message);
    setPage(next);
    refresh((v) => v + 1);
  }
  const selected = rows?.find((e) => keyOf(e.target) === picked) ?? rows?.[0];
  return (
    <>
      <button className="pm-btn rv-refresh" onClick={() => reload()}>
        <RefreshCw size={15} />
        一覧を更新
      </button>
      {notice && (
        <p role="status" className="rv-note">
          {notice}
        </p>
      )}
      {error ? (
        <p role="alert">{error}</p>
      ) : !rows ? (
        <p role="status">一覧を取得中…</p>
      ) : (
        <div className="rv-grid">
          <aside>
            <h2>
              担当の下書き <small>{rows.length} 件</small>
            </h2>
            {!rows.length && <p className="rv-note">表示できる下書きはありません。</p>}
            {rows.map((e) => (
              <button
                key={keyOf(e.target)}
                className="rv-item"
                aria-pressed={e === selected}
                onClick={() => pick(keyOf(e.target))}
              >
                <small>{e.target.scope}</small>
                <strong>{e.target.id}</strong>
                <span>
                  {e.target.serial} <span className="rv-state">{label(e)}</span>
                </span>
              </button>
            ))}
            {(page > 0 || rows.length === 30) && (
              <div className="pm-actions">
                <button
                  className="pm-ico"
                  aria-label="前のページ"
                  disabled={!page}
                  onClick={() => reload(page - 1)}
                >
                  <ChevronLeft />
                </button>
                {page + 1}
                <button
                  className="pm-ico"
                  aria-label="次のページ"
                  disabled={rows.length < 30}
                  onClick={() => reload(page + 1)}
                >
                  <ChevronRight />
                </button>
              </div>
            )}
          </aside>
          {selected && (
            <ReviewPanel
              key={keyOf(selected.target) + ':' + version}
              tenant={tenant}
              target={selected.target}
              done={(msg) => reload(page, msg)}
            />
          )}
        </div>
      )}
    </>
  );
}

export function DraftReviewPage() {
  const user = useAuthStore((state) => state.user);
  const tenant = useAuthStore((state) => state.currentTenant);
  return (
    <div className="pm pm-admin rv">
      <div className="pm-head">
        <Link className="pm-ico" aria-label="ステンシル管理へ戻る" to="/promarker/stencils">
          <ArrowLeft />
        </Link>
        <h1>
          下書きレビュー <span>{tenant?.displayName}</span>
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
