import { useState, useEffect, useRef, useCallback } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { toast } from '@mirel/ui';
import {
  PanelLeft,
  FileJson,
  RotateCcw,
  Play,
  Settings2,
  RefreshCw,
  Eraser,
  ArrowRight,
  ChevronRight,
  PenLine,
  SlidersHorizontal,
} from 'lucide-react';
import { useSuggest } from '../hooks/useSuggest';
import { useGenerate, download } from '../hooks/useGenerate';
import { useReloadStencilMaster } from '../hooks/useReloadStencilMaster';
import { useParameterForm } from '../hooks/useParameterForm';
import { useExplorer } from '../hooks/useExplorer';
import { useCatalog } from '../hooks/useCatalog';
import { StencilSelector } from '../components/StencilSelector';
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

export function ProMarkerPage() {
  const navigate = useNavigate();
  const [query, setQuery] = useSearchParams();
  const catalog = useCatalog();
  const filters = useExplorer(catalog);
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
  const config = model?.stencil?.config;
  const item = catalog.stencils.find((x) => x.id === id);
  const busy = fetching || generate.isPending || reload.isPending;
  const input = JSON.stringify(form.watch() ?? {});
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
      } else if (!model && !request.current) void handle('*', '*', '*');
    });
    return () => {
      active = false;
    };
  }, [initCategory, initId, initSerial, handle, model, setQuery]);

  const choose = async (entry: StencilListItem) => {
    if (await handle(entry.categoryId, entry.id, entry.latestSerial)) {
      if (window.innerWidth < 1024) toggle(false);
      target.current?.closest('main')?.scrollTo({ top: 0 });
    }
  };
  const run = async () => {
    if (!serial || busy || !(await form.validateAll())) return;
    const ticket = request.current;
    const values = form.getValues();
    try {
      const { blob, filename } = await generate.mutateAsync({
        ...values,
        stencilCategoy: category,
        stencilCanonicalName: id,
        serialNo: serial,
      });
      download(blob, filename);
      catalog.update('recent', id);
      const next: Archive = { blob, filename, input: JSON.stringify(values), files: [] };
      try {
        const { readPreview } = await import('../utils/preview');
        if (blob.size <= 16 * 1024 * 1024) next.files = readPreview(new Uint8Array(await blob.arrayBuffer()));
      } catch {
        /* The archive can still be downloaded even if it cannot be displayed. */
      }
      if (ticket !== request.current) return;
      setPrevious(archive?.files);
      setArchive(next);
      showResult(true);
      toast({ ...toastMessages.generateSuccess });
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
  return (
    <div className="pm" ref={target}>
      <div className="pm-head">
        <button
          className="pm-ico"
          aria-label="ステンシルエクスプローラーを切り替え"
          title="ステンシルエクスプローラー"
          aria-expanded={open}
          onClick={() => toggle(!open)}
        >
          <PanelLeft />
        </button>
        <h1>
          ProMarker <span>ワークスペース</span>
        </h1>
        <div className="pm-tools">
          <button
            className="pm-ico"
            title="マスタをリロード"
            data-testid="reload-stencil-btn"
            disabled={busy}
            onClick={refresh}
          >
            <RefreshCw />
          </button>
          <button
            className="pm-btn"
            data-testid="manage-stencils-btn"
            onClick={() => navigate('/promarker/stencils')}
          >
            <Settings2 size={16} />
            ステンシル管理
          </button>
        </div>
      </div>
      {failure && (
        <div role="alert" className="pm-error">
          {failure}
        </div>
      )}
      <div className={'pm-layout' + (open ? '' : ' pm-closed')}>
        {open && (
          <Explorer filters={filters} catalog={catalog} selected={id} onSelect={choose} disabled={busy} />
        )}
        <div className="pm-work">
          <section className="pm-box pm-select">
            <StencilSelector
              categories={categories}
              stencils={stencils}
              serials={serials}
              disabled={busy}
              onCategoryChange={(v) => void handle(v, '*', '*')}
              onStencilChange={(v) => void handle(category, v, '*')}
              onSerialChange={(v) => void handle(category, id, v)}
            />
          </section>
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
            </div>
            <button
              className="pm-btn pm-primary"
              data-testid="generate-btn"
              disabled={!serial || busy || !form.isValid}
              onClick={run}
            >
              <Play size={15} fill="currentColor" />
              {generate.isPending ? '生成中…' : 'コードを生成'}
            </button>
          </div>
          {busy && (
            <div role="status" data-testid="loading-indicator">
              処理中…
            </div>
          )}
          {!serial ? (
            <section className="pm-start pm-box">
              <h2>何を作りますか？</h2>
              <p>用途からステンシルを選び、パラメータを入力してコードを生成します。</p>
              {!filters.items.length && catalog.status === 'ready' && (
                <div className="pm-empty">
                  現在の条件に一致するステンシルはありません。
                  <button
                    className="pm-btn"
                    onClick={() => {
                      filters.search('');
                      filters.choose('すべて');
                      filters.setPath([]);
                    }}
                  >
                    絞り込みを解除
                  </button>
                </div>
              )}
              {filters.items.map((s) => (
                <button className="pm-start-item" disabled={busy} onClick={() => choose(s)} key={s.id}>
                  <Glyph name={iconKey(s)} />
                  <span>
                    <small>{getUseCasePath(s).join(' / ')}</small>
                    <strong>{s.name}</strong>
                    <span>{s.description}</span>
                  </span>
                  <ArrowRight size={16} />
                </button>
              ))}
            </section>
          ) : (
            <>
              <div data-testid="stencil-info" className="pm-info">
                {item && <Glyph name={iconKey(item)} />}
                <div>
                  <div className="pm-crumb">
                    {item &&
                      getUseCasePath(item).map((step, i) => (
                        <span key={i}>
                          {i > 0 && <ChevronRight size={12} />}
                          {step}
                        </span>
                      ))}
                  </div>
                  <h2>{config?.name || item?.name || id}</h2>
                </div>
                {item && <Favorite item={item} catalog={catalog} />}
                <button
                  className="pm-ico"
                  title="この版を編集"
                  onClick={() => navigate(editorUrl(id, serial, 'edit'))}
                >
                  <PenLine />
                </button>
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
                    生成結果 {archive.input !== input ? '・未反映' : ''}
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
                <GeneratedFiles archive={archive} previous={previous} dirty={archive.input !== input} />
              )}
            </>
          )}
        </div>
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
          }}
        />
      )}
    </div>
  );
}
export default function ProMarkerPageWithErrorBoundary() {
  return (
    <ErrorBoundary>
      <ProMarkerPage />
    </ErrorBoundary>
  );
}
