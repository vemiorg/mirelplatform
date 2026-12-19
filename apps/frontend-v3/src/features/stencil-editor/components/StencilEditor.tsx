import { useEffect, useState } from 'react';
import { Link, Navigate, useParams, useSearchParams, useNavigate } from 'react-router-dom';
import { ArrowLeft, History, PenLine } from 'lucide-react';
import { useAuthStore } from '@/stores/authStore';
import { loadStencil } from '../api/stencil-editor-api';
import { review } from '../api/draftReviews';
import { settingsPath, workUrl, type Versions } from '../api/work';
import type { LoadStencilResponse } from '../types';
import { CodeWorkspace } from './CodeWorkspace';
import { RevisionDiff } from './RevisionDiff';
import { HistoryDialog } from './HistoryDialog';
import { PreviewPanel } from './PreviewPanel';
import '@/features/promarker/workspace.css';

export function StencilEditor() {
  const path = useParams()['*'] ?? '';
  const [params] = useSearchParams();
  const parts = path.split('/');
  const serial = parts.pop()!;
  const id = '/' + parts.join('/');
  const admin = useAuthStore((s) => s.user?.roles?.includes('ADMIN'));
  const tenant = useAuthStore((s) => s.currentTenant?.tenantId);
  if (!serial || !parts.length) return <p role="alert">ステンシル ID と版番号を確認してください。</p>;
  if (params.get('mode') === 'edit' && admin) return <Navigate replace to={workUrl(id, serial)} />;
  return (
    <Master
      key={JSON.stringify([tenant, path, admin])}
      tenant={admin ? tenant : undefined}
      id={id}
      serial={serial}
    />
  );
}

function Master({ tenant, id, serial }: { tenant?: string; id: string; serial: string }) {
  const navigate = useNavigate();
  const [source, set] = useState<LoadStencilResponse>();
  const [versions, catalog] = useState<Versions>();
  const [error, fail] = useState(false);
  const [history, showHistory] = useState(false);
  const [preview, showPreview] = useState(false);
  const [diff, compare] = useState('');
  const [restore, open] = useState('');
  useEffect(() => {
    let active = true;
    loadStencil(id, serial)
      .then((r) => {
        if (active) set(r);
      })
      .catch(() => {
        if (active) fail(true);
      });
    if (tenant)
      review<Versions>(tenant, '/versions')
        .then((r) => {
          if (active) catalog(r);
        })
        .catch(() => {
          if (active) catalog(undefined);
        });
    return () => {
      active = false;
    };
  }, [tenant, id, serial]);
  const work = versions?.work.find((k) => k.id === id);
  if (restore) return <Navigate to={workUrl(id, restore)} />;
  if (error)
    return (
      <p role="alert">
        指定された版を取得できません。<Link to="/promarker/stencils">一覧へ戻る</Link>
      </p>
    );
  if (!source) return <p role="status">読み込み中…</p>;
  const files = Object.fromEntries(source.files.map((f) => [f.path, f.content]));
  return (
    <div className="pm pm-admin rv">
      <div className="pm-head">
        <Link className="pm-ico" aria-label="一覧へ戻る" to="/promarker/stencils">
          <ArrowLeft />
        </Link>
        <h1>{source.config.name}</h1>
        <code>{serial}</code>
        <div className="pm-tools">
          <button className="pm-btn" onClick={() => showHistory(true)}>
            <History size={15} />
            履歴
          </button>
          <button className="pm-btn" onClick={() => showPreview(true)}>
            プレビュー
          </button>
          {versions?.editable && (
            <>
              <Link className="pm-btn" to={workUrl(id, serial, true)}>
                設定
              </Link>
              <Link className="pm-btn pm-primary" to={workUrl(id, serial)}>
                <PenLine size={15} />
                {work ? '作業版を再開' : '編集'}
              </Link>
            </>
          )}
        </div>
      </div>
      <CodeWorkspace
        files={files}
        baseline={files}
        active
        readOnly
        edit={versions?.editable ? () => navigate(workUrl(id, serial)) : undefined}
      />
      {history && (
        <HistoryDialog
          stencilId={id}
          currentSerial={serial}
          versions={source.versions}
          onShowDiff={(_, other) => compare(other)}
          onRestore={versions?.editable && !work ? async (rev) => open(rev) : undefined}
          onClose={() => showHistory(false)}
        />
      )}
      {diff && <RevisionDiff id={id} from={diff} to={serial} close={() => compare('')} />}
      {preview && (
        <PreviewPanel
          config={source.config}
          yamlContent={files[settingsPath] ?? ''}
          templateContents={Object.fromEntries(
            Object.entries(files).filter(([path]) => path.endsWith('.ftl')),
          )}
          onClose={() => showPreview(false)}
        />
      )}
    </div>
  );
}
