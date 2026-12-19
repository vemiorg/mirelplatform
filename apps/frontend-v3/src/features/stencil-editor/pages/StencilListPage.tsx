import { useAuthStore } from '@/stores/authStore';
import { review } from '../api/draftReviews';
import { workUrl, type Versions as Overview } from '../api/work';
import { useState, useEffect } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  ClipboardCheck,
  Plus,
  ArrowLeft,
  Search,
  Settings2,
  PenLine,
  History,
  Copy,
  Eye,
  Play,
  RefreshCw,
  GitCompareArrows,
} from 'lucide-react';
import { toast } from '@mirel/ui';
import { McpAccess } from '@/features/promarker/components/McpAccess';
import { TagFilter, TagList } from '@/features/promarker/components/Tags';
import { tagOptions, tagsOf, withTags } from '@/features/promarker/utils/tags';
import { useCatalog } from '@/features/promarker/hooks/useCatalog';
import { browse, editorUrl, iconKey, getUseCasePath, workspaceUrl } from '@/features/promarker/utils/catalog';
import { Glyph, Favorite } from '@/features/promarker/components/Explorer';
import { StencilManageDialog } from '../components/StencilManageDialog';
import { RevisionDiff } from '../components/RevisionDiff';
import { getVersionHistory } from '../api/stencil-editor-api';
import type { StencilListItem, VersionInfo } from '../types';
import '@/features/promarker/workspace.css';

function Versions({ item }: { item: StencilListItem }) {
  const [versions, list] = useState<VersionInfo[]>();
  const [busy, loading] = useState(false);
  const [compare, set] = useState('');
  const navigate = useNavigate();
  const toggle = async () => {
    if (versions) {
      list(undefined);
      return;
    }
    loading(true);
    try {
      list(await getVersionHistory(item.id));
    } catch {
      toast({ title: '履歴の読み込みに失敗しました', variant: 'destructive' });
    } finally {
      loading(false);
    }
  };
  return (
    <>
      <button className="pm-btn pm-history" aria-expanded={!!versions} disabled={busy} onClick={toggle}>
        <History size={15} />
        履歴 {item.versionCount}
      </button>
      {versions && (
        <div className="pm-versions">
          {versions.map((v) => (
            <div key={v.serial}>
              <strong>{v.serial}</strong>
              <small>{new Date(v.createdAt).toLocaleDateString('ja-JP')}</small>
              <button onClick={() => navigate(workspaceUrl(item, v.serial))}>使う</button>
              <button onClick={() => navigate(editorUrl(item.id, v.serial, 'view'))}>参照</button>
              {v.serial !== item.latestSerial && (
                <button onClick={() => set(v.serial)}>
                  <GitCompareArrows size={14} />
                  最新版と比較
                </button>
              )}
            </div>
          ))}
        </div>
      )}
      {compare && <RevisionDiff id={item.id} from={compare} to={item.latestSerial} close={() => set('')} />}
    </>
  );
}

export function StencilListPage() {
  const catalog = useCatalog();
  const admin = useAuthStore((state) => state.user?.roles?.includes('ADMIN'));
  const tenant = useAuthStore((s) => s.currentTenant?.tenantId);
  const actor = useAuthStore((s) => s.user?.userId);
  const [overview, set] = useState<{ owner: string; data?: Overview }>();
  const owner = JSON.stringify([tenant, actor]);
  const versions = admin && overview?.owner === owner ? overview.data : undefined;
  const enabled = admin && catalog.versions?.reviews;
  useEffect(() => {
    if (!tenant || !enabled || catalog.status !== 'ready') return;
    let active = true;
    review<Overview>(tenant, '/versions')
      .then((data) => {
        if (active) set({ owner, data });
      })
      .catch(() => {
        if (active) set({ owner });
      });
    return () => {
      active = false;
    };
  }, [tenant, enabled, catalog.status, owner]);
  const editable = admin && catalog.versions?.work && versions?.editable;
  const work = new Map(versions?.work.map((w) => [w.id, w]));

  const navigate = useNavigate();
  const [q, search] = useState('');
  const [category, filter] = useState('');
  const [starred, star] = useState(false);
  const [order, sort] = useState('更新順');
  const [dialog, manage] = useState<{ item?: StencilListItem; copy?: boolean }>();
  const [tags, setTags] = useState<string[]>([]);
  const options = tagOptions(catalog.stencils);
  const rows = browse(withTags(catalog.stencils, tags), [], q).items.filter(
    (item) => (!category || item.categoryId === category) && (!starred || catalog.stars.includes(item.id)),
  );
  rows.sort((a, b) =>
    order === '更新順'
      ? b.latestSerial.localeCompare(a.latestSerial)
      : order === '版数順'
        ? b.versionCount - a.versionCount
        : a.name.localeCompare(b.name, 'ja'),
  );
  const extras = new Map<string, { serial: string; scope?: string; live?: boolean }>();
  for (const { id, serial, scope } of versions?.live ?? []) extras.set(id, { serial, scope, live: true });
  for (const w of versions?.work ?? []) extras.set(w.id, { serial: w.serial });
  for (const i of catalog.stencils) extras.delete(i.id);
  const managed = [...extras].filter(
    ([id, v]) =>
      !starred &&
      !tags.length &&
      (!category || id.startsWith(category + '/')) &&
      (id + ' ' + v.serial).toLowerCase().includes(q.trim().toLowerCase()),
  );
  return (
    <div className="pm pm-admin">
      <div className="pm-head">
        <button className="pm-ico" title="ProMarkerへ戻る" onClick={() => navigate('/promarker')}>
          <ArrowLeft />
        </button>
        <h1>ステンシル管理</h1>
        <div className="pm-tools">
          {admin && catalog.versions?.reviews && (
            <button className="pm-btn" onClick={() => navigate('/promarker/reviews')}>
              <ClipboardCheck size={16} />
              版管理・公開
            </button>
          )}
          <McpAccess catalog={catalog} />
          <button className="pm-ico" title="一覧を更新" onClick={catalog.refresh}>
            <RefreshCw />
          </button>
          {editable && (
            <button
              className="pm-btn pm-primary"
              disabled={!catalog.categories.length}
              onClick={() => manage({})}
            >
              <Plus size={17} />
              新規作成
            </button>
          )}
        </div>
      </div>
      {admin && catalog.status === 'ready' && (!enabled || overview?.owner === owner) && !editable && (
        <p className="pm-empty">作業版の保存は無効です。管理者に版管理の設定を依頼してください。</p>
      )}
      <div className="pm-filters">
        <div className="pm-search">
          <Search size={16} />
          <input
            aria-label="管理一覧を検索"
            placeholder="名前・ID・用途で検索"
            value={q}
            onChange={(e) => search(e.target.value)}
          />
        </div>
        <select aria-label="カテゴリフィルター" value={category} onChange={(e) => filter(e.target.value)}>
          <option value="">すべてのカテゴリ</option>
          {catalog.categories.map((c) => (
            <option key={c.id} value={c.id}>
              {c.name}
            </option>
          ))}
        </select>
        <select aria-label="並び替え" value={order} onChange={(e) => sort(e.target.value)}>
          {['更新順', '名前順', '版数順'].map((label) => (
            <option key={label}>{label}</option>
          ))}
        </select>
        <button className="pm-btn" aria-pressed={starred} onClick={() => star(!starred)}>
          お気に入り
        </button>
      </div>
      <TagFilter options={tagOptions(rows)} tags={tags} setTags={setTags} />
      {catalog.status === 'loading' ? (
        <p>読み込み中…</p>
      ) : catalog.status === 'failed' ? (
        <p role="alert">一覧を取得できませんでした。再度更新してください。</p>
      ) : (
        <>
          <div className="pm-label">{rows.length + managed.length} 件のステンシル</div>
          {managed.map(([id, v]) => (
            <article key={id} className="pm-box pm-admin-row">
              <div className="pm-info">
                <h2>{id}</h2>
                <code>
                  {v.live ? '公開版' : '作業版'} {v.serial}
                </code>
              </div>
              <div className="pm-actions">
                {v.live ? (
                  (versions?.live ?? [])
                    .filter((row) => row.id === id)
                    .map((row) => (
                      <button
                        key={row.scope}
                        className="pm-btn"
                        onClick={() =>
                          navigate(
                            '/promarker/reviews?' +
                              new URLSearchParams({ id, serial: row.serial, scope: row.scope }),
                          )
                        }
                      >
                        {row.scope} {row.serial}
                      </button>
                    ))
                ) : (
                  <>
                    <button className="pm-btn" onClick={() => navigate(workUrl(id))}>
                      <PenLine size={15} />
                      作業版を再開
                    </button>
                    <button className="pm-btn" onClick={() => navigate(workUrl(id, undefined, true))}>
                      <Settings2 size={15} />
                      設定
                    </button>
                  </>
                )}
              </div>
            </article>
          ))}
          {rows.map((item) => (
            <article className="pm-box pm-admin-row" key={item.id + item.latestSerial}>
              <div className="pm-info">
                <Glyph name={iconKey(item)} />
                <div>
                  <small>{getUseCasePath(item).join(' / ')}</small>
                  <h2>{item.name}</h2>
                  <TagList tags={tagsOf(item)} />
                </div>
                <Favorite catalog={catalog} item={item} />
                {work.has(item.id) && <code>作業版 {work.get(item.id)?.serial}</code>}
                <code>{item.latestSerial}</code>
              </div>
              <p>{item.description}</p>
              <small>
                {item.id} · {item.lastUpdate} {item.lastUpdateUser}
              </small>
              <div className="pm-actions">
                <button className="pm-btn" onClick={() => navigate(workspaceUrl(item))}>
                  <Play size={14} />
                  使う
                </button>
                <button
                  className="pm-btn"
                  onClick={() => navigate(editorUrl(item.id, item.latestSerial, 'view'))}
                >
                  <Eye size={15} />
                  参照
                </button>
                {editable && (
                  <>
                    <button className="pm-btn" onClick={() => navigate(workUrl(item.id, item.latestSerial))}>
                      <PenLine size={15} />
                      {work.has(item.id) ? '作業版を再開' : '編集'}
                    </button>
                    <button
                      className="pm-btn"
                      onClick={() => navigate(workUrl(item.id, item.latestSerial, true))}
                    >
                      <Settings2 size={15} />
                      設定
                    </button>
                    <button className="pm-btn" onClick={() => manage({ item, copy: true })}>
                      <Copy size={15} />
                      複製
                    </button>
                  </>
                )}
                <Versions item={item} />
              </div>
            </article>
          ))}
          {!rows.length && !managed.length && <p className="pm-empty">一致するステンシルはありません。</p>}
        </>
      )}
      {dialog && (
        <StencilManageDialog
          {...dialog}
          categories={catalog.categories}
          suggestions={options.map((o) => o.name)}
          onClose={() => manage(undefined)}
          onSaved={(id) => {
            manage(undefined);
            navigate(workUrl(id));
          }}
        />
      )}
    </div>
  );
}
