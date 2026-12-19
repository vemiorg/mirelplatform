import { useState, useEffect, useRef, useCallback } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { toast } from '@mirel/ui';
import {
  PanelLeft,
  FileJson,
  RotateCcw,
  Eye,
  Settings2,
  RefreshCw,
  Eraser,
  ChevronRight,
  PenLine,
  SlidersHorizontal,
} from 'lucide-react';
import { useAuthStore } from '@/stores/authStore';
import { useSuggest } from '../hooks/useSuggest';
import { useGenerate } from '../hooks/useGenerate';
import { useReloadStencilMaster } from '../hooks/useReloadStencilMaster';
import { useParameterForm } from '../hooks/useParameterForm';
import { useExplorer } from '../hooks/useExplorer';
import { useWorkspaceCatalog } from '../hooks/useWorkspaceCatalog';
import { PublishedForm } from './PublishedCatalog';
import { McpAccess } from '../components/McpAccess';
import { tagsOf } from '../utils/tags';
import { TagList } from '../components/Tags';
import { RevisionPicker } from '../components/RevisionPicker';
import { ParameterFields } from '../components/ParameterFields';
import { JsonEditor } from '../components/JsonEditor';
import { ErrorBoundary } from '../components/ErrorBoundary';
import { Explorer, Favorite, Glyph } from '../components/Explorer';
import { GeneratedFiles, type Archive } from '../components/GeneratedFiles';
import type { DataElement, SuggestResult } from '../types/api';
import { toastMessages } from '../constants/toastMessages';
import { getUseCasePath, iconKey, editorUrl } from '../utils/catalog';
import type { StencilListItem } from '@/features/stencil-editor/types';
import '../workspace.css';

const empty = { items: [], selected: '' };
type Values = Array<{ id: string; value: string }>;

export function ProMarkerPage({ publishedOnly = false }: { publishedOnly?: boolean }) {
  const navigate = useNavigate();
  const [query, setQuery] = useSearchParams();
  const tenant = useAuthStore((s) => s.currentTenant?.tenantId);
  const [only, restrict] = useState(publishedOnly);
  const catalog = useWorkspaceCatalog(tenant, only);
  const [published, choosePublished] = useState<StencilListItem>();
  const admin = useAuthStore((s) => s.user?.roles?.includes('ADMIN'));
  const filters = useExplorer(catalog, publishedOnly);
  const { mutateAsync: suggest, isPending: fetching } = useSuggest();
  const generate = useGenerate();
  const reload = useReloadStencilMaster();
  const [model, select] = useState<SuggestResult>();
  const [parameters, setParameters] = useState<DataElement[]>([]);
  const [snapshot, edit] = useState<DataElement[] | null>(null);
  const [archive, setArchive] = useState<Archive>();
  const [previous, setPrevious] = useState<Archive['files']>();
  const [result, showResult] = useState(false);
  const [open, toggle] = useState(true);
  const [failure, fail] = useState('');
  const request = useRef(0);
  const target = useRef<HTMLDivElement>(null);
  const form = useParameterForm(parameters);
  const categories = model?.fltStrStencilCategory ?? empty;
  const stencils = model?.fltStrStencilCd ?? empty;
  const serials = model?.fltStrSerialNo ?? empty;
  const category = categories.selected || '',
    id = stencils.selected || '',
    serial = serials.selected || '';
  const hasSelection = !!(published || serial);
  const config = model?.stencil?.config;
  const item = catalog.stencils.find((x) => x.id === id);
  const current = config ? { ...config, id } : item;
  const busy = fetching || generate.isPending || reload.isPending;
  const input = JSON.stringify(form.watch() ?? {});
  const dirty = !!archive && archive.input !== input;
  const handle = useCallback(
    async (cat: string, stencil: string, revision: string, values?: Values) => {
      const ticket = ++request.current;
      try {
        const response = await suggest({
          stencilCategoy: cat,
          stencilCanonicalName: stencil,
          serialNo: revision,
          selectFirstIfWildcard: revision === '*' && cat !== '*',
        });
        if (ticket !== request.current) return;
        const next = response.data?.model;
        if (!next || response.errors?.length)
          throw Error(response.errors?.join(' ') || 'ステンシルを取得できません。');
        if (
          stencil !== '*' &&
          (next.fltStrStencilCd?.selected !== stencil ||
            !next.fltStrSerialNo?.selected ||
            (revision !== '*' && next.fltStrSerialNo.selected !== revision))
        )
          throw Error('指定したステンシルまたは版がありません。マスタを再読み込みしてください。');
        const fields = next.params?.childs ?? [];
        if (values?.some((v) => !fields.some((f) => f.id === v.id)))
          throw Error('定義にないパラメータが含まれています。');
        fail('');
        choosePublished(undefined);
        select(next);
        setParameters(
          fields.map((f) => ({ ...f, value: values?.find((v) => v.id === f.id)?.value ?? f.value })),
        );
        if (!values || stencil !== id || revision !== serial) {
          setArchive(undefined);
          setPrevious(undefined);
        }
        showResult(false);
        return next;
      } catch (e) {
        if (ticket === request.current) fail(e instanceof Error ? e.message : 'ステンシルを取得できません。');
        return undefined;
      }
    },
    [suggest, id, serial],
  );
  const initCategory = query.get('category'),
    initId = query.get('stencil'),
    initSerial = query.get('serial');
  useEffect(() => {
    let active = true;
    // Coalesce the StrictMode mount cycle and cancel obsolete URL selections.
    queueMicrotask(() => {
      if (!active) return;
      if (initCategory && initId && initSerial) {
        void handle(initCategory, initId, initSerial);
        setQuery({}, { replace: true });
        if (window.innerWidth < 1024) toggle(false);
      }
    });
    return () => {
      active = false;
    };
  }, [initCategory, initId, initSerial, handle, setQuery]);

  // In the single-pane layout the explorer would cover the active form or preview.
  useEffect(() => {
    if (!hasSelection || !window.matchMedia) return;
    const narrow = window.matchMedia('(max-width: 1023px)');
    const collapse = () => {
      if (narrow.matches) toggle(false);
    };
    narrow.addEventListener('change', collapse);
    return () => narrow.removeEventListener('change', collapse);
  }, [hasSelection]);

  const choose = async (entry: StencilListItem) => {
    if (entry.published) {
      ++request.current;
      fail('');
      select(undefined);
      setArchive(undefined);
      setPrevious(undefined);
      choosePublished(entry);
      if (window.innerWidth < 1024) toggle(false);
      target.current?.closest('main')?.scrollTo({ top: 0 });
      return;
    }
    if (
      (entry.id === id && entry.latestSerial === serial) ||
      (await handle(entry.categoryId, entry.id, entry.latestSerial))
    ) {
      if (window.innerWidth < 1024) toggle(false);
      target.current?.closest('main')?.scrollTo({ top: 0 });
    }
  };
  const run = async () => {
    if (!serial || busy || !(await form.validateAll())) return;
    const ticket = request.current;
    const values = form.getValues();
    try {
      const preview = await generate.mutateAsync({
        ...values,
        stencilCategoy: category,
        stencilCanonicalName: id,
        serialNo: serial,
      });
      if (ticket !== request.current) return;
      catalog.update('recent', id);
      setPrevious(archive?.files);
      setArchive({ ...preview, input: JSON.stringify(values) });
      showResult(true);
      target.current?.closest('main')?.scrollTo({ top: 0 });
    } catch {
      /* useGenerate reports errors */
    }
  };
  const clear = async () => {
    if (await handle('*', '*', '*')) {
      toggle(true);
      toast({ ...toastMessages.clearAll, variant: 'info' });
    }
  };
  const reset = async () => {
    if (await handle(category, id, serial)) toast({ ...toastMessages.clearStencil, variant: 'info' });
  };
  const refresh = async () => {
    try {
      await reload.mutateAsync();
      catalog.refresh();
      await handle('*', '*', '*');
      toggle(true);
    } catch {
      /* reported by hook */
    }
  };
  const jsonButton = (
    <button
      className="pm-btn"
      data-testid="json-edit-btn"
      disabled={busy}
      onClick={() => {
        const values = form.getValues();
        edit(parameters.map((f) => ({ ...f, value: values[f.id] ?? f.value })));
      }}
    >
      <FileJson size={16} />
      JSON 編集
    </button>
  );
  return (
    <div className="pm" ref={target}>
      <div className="pm-head">
        {hasSelection && (
          <button
            className="pm-ico"
            aria-label="ステンシルエクスプローラーを切り替え"
            title="ステンシルエクスプローラー"
            aria-expanded={open}
            onClick={() => toggle(!open)}
          >
            <PanelLeft />
          </button>
        )}
        <h1>ProMarker</h1>
        <div className="pm-tools">
          {!hasSelection && jsonButton}
          <McpAccess
            catalog={catalog}
            id={published?.published?.id ?? id}
            serial={published?.latestSerial ?? serial}
          />
          <button
            className="pm-ico"
            title="マスタをリロード"
            data-testid="reload-stencil-btn"
            disabled={busy}
            onClick={refresh}
          >
            <RefreshCw />
          </button>
          {admin && (
            <button
              className="pm-btn"
              data-testid="manage-stencils-btn"
              onClick={() => navigate('/promarker/stencils')}
            >
              <Settings2 size={16} />
              ステンシル管理
            </button>
          )}
        </div>
      </div>
      {failure && (
        <div role="alert" className="pm-error">
          {failure}
        </div>
      )}
      {busy && (
        <div role="status" data-testid="loading-indicator">
          処理中…
        </div>
      )}
      {catalog.indexFailed && (
        <div className="rv-actions" role="alert">
          公開版を取得できません。
          <button className="pm-btn" onClick={catalog.refresh}>
            再読み込み
          </button>
        </div>
      )}
      <div className={!hasSelection ? 'pm-browser' : open ? 'pm-layout' : 'pm-closed'}>
        {(!hasSelection || open) && (
          <Explorer
            filters={filters}
            catalog={catalog}
            selected={published?.id ?? id}
            onSelect={choose}
            disabled={busy}
            onlyPublished={only}
            onPublishedFilter={(v) => {
              restrict(v);
              filters.setPath([]);
              filters.setTags([]);
              filters.choose('一覧');
            }}
          />
        )}
        {published?.published && tenant && (
          <div className="pm-work rv">
            <PublishedForm
              key={published.id}
              tenant={tenant}
              selected={published.published}
              back={() => {
                choosePublished(undefined);
                toggle(true);
                catalog.refresh();
              }}
              generated={() => catalog.update('recent', published.id)}
            />
          </div>
        )}
        {serial && (
          <div className="pm-work">
            <div data-testid="stencil-info" className="pm-info">
              {current && <Glyph name={iconKey(current)} />}
              <div>
                <div className="pm-crumb">
                  {current &&
                    getUseCasePath(current).map((step, i) => (
                      <span key={i}>
                        {i > 0 && <ChevronRight size={12} />}
                        {step}
                      </span>
                    ))}
                </div>
                <h2>{config?.name || item?.name || id}</h2>
                {current && <TagList tags={tagsOf(current)} />}
              </div>
              <RevisionPicker
                serials={serials}
                disabled={busy}
                onChange={(v) => void handle(category, id, v)}
              />
              {item && <Favorite item={item} catalog={catalog} />}
              {admin && catalog.versions?.work && (
                <button
                  className="pm-ico"
                  title="この版を編集"
                  onClick={() => navigate(editorUrl(id, serial, 'edit'))}
                >
                  <PenLine />
                </button>
              )}
            </div>
            {config?.description && (
              <details className="pm-details">
                <summary>ステンシルの説明</summary>
                <p>{config.description}</p>
                <small>
                  {config.lastUpdate} {config.lastUpdateUser}
                </small>
              </details>
            )}
            {archive && (
              <div className="pm-tabs pm-view">
                <button aria-pressed={!result} onClick={() => showResult(false)}>
                  <SlidersHorizontal size={15} />
                  パラメータ入力
                </button>
                <button aria-pressed={result} onClick={() => showResult(true)}>
                  <Eye size={15} />
                  プレビュー{dirty ? '・未反映' : ''}
                </button>
              </div>
            )}
            {(!result || dirty) && (
              <div className="pm-run">
                <div className="pm-tools">
                  <button
                    className="pm-ico"
                    title="入力をクリア"
                    data-testid="clear-all-btn"
                    disabled={busy}
                    onClick={clear}
                  >
                    <Eraser />
                  </button>
                  <button
                    className="pm-ico"
                    title="ステンシル再取得"
                    data-testid="clear-stencil-btn"
                    disabled={!serial || busy}
                    onClick={reset}
                  >
                    <RotateCcw />
                  </button>
                  {jsonButton}
                </div>
                <button
                  className="pm-btn pm-primary"
                  data-testid="generate-btn"
                  disabled={!serial || busy || !form.isValid}
                  onClick={run}
                >
                  <Eye size={16} />
                  {generate.isPending ? '作成中…' : archive ? 'プレビューを更新' : 'プレビューを作成'}
                </button>
              </div>
            )}
            <div hidden={result}>
              {parameters.length ? (
                <ParameterFields key={id + serial} parameters={parameters} form={form} disabled={busy} />
              ) : (
                <p>入力項目はありません。</p>
              )}
            </div>
            {result && archive && (
              <GeneratedFiles
                key={archive.filename}
                archive={archive}
                previous={previous}
                dirty={dirty}
                busy={busy}
              />
            )}
          </div>
        )}
      </div>
      {snapshot && (
        <JsonEditor
          open
          onOpenChange={(visible) => {
            if (!visible) edit(null);
          }}
          category={category}
          stencil={id}
          serial={serial}
          parameters={snapshot}
          onApply={async (v) => {
            if (!(await handle(v.stencilCategory, v.stencilCd, v.serialNo, v.dataElements)))
              throw Error('JSONを反映できません');
            if (window.innerWidth < 1024) toggle(false);
          }}
        />
      )}
    </div>
  );
}
export default function ProMarkerPageWithErrorBoundary({
  publishedOnly = false,
}: {
  publishedOnly?: boolean;
}) {
  const key = useAuthStore((s) => JSON.stringify([s.currentTenant?.tenantId, s.user?.userId, publishedOnly]));
  return (
    <ErrorBoundary>
      <ProMarkerPage key={key} publishedOnly={publishedOnly} />
    </ErrorBoundary>
  );
}
