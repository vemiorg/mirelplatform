import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { ArrowLeft } from 'lucide-react';
import { useAuthStore } from '@/stores/authStore';
import { catalogCall } from '@/features/stencil-editor/api/draftReviews';
import { GeneratedFiles, type Archive } from '../components/GeneratedFiles';
import '../workspace.css';
import '@/features/stencil-editor/pages/draftReview.css';

type Revision = { id: string; serial: string };
type Description = {
  generationAllowed: boolean;
  inputs?: {
    id: string;
    name?: string;
    type: string;
    readOnly: boolean;
    required?: boolean;
    options?: string[];
    hasDefault?: boolean;
  }[];
  pin?: string;
  inputSchema?: unknown;
};
const message = (e: unknown) =>
  e instanceof Error && !(e instanceof TypeError)
    ? e.message
    : '通信に失敗しました。もう一度お試しください。';

function Catalog({ tenant }: { tenant: string }) {
  const [rows, list] = useState<Revision[]>([]);
  const [query, search] = useState('');
  const [selected, pick] = useState<Revision>();
  const [spec, set] = useState<Description>();
  const [text, edit] = useState('{}');
  const [values, fill] = useState<Record<string, string>>({});
  const [finding, find] = useState(true);
  const stamp = spec?.pin ? text : JSON.stringify(values);
  const [result, show] = useState<Archive>();
  const [busy, start] = useState(false);
  const [error, fail] = useState('');
  useEffect(() => {
    let live = true;
    if (selected) return;

    const timer = setTimeout(() => {
      catalogCall<{ stencils: Revision[] }>(tenant, 'search', { query })
        .then((r) => {
          if (live) {
            list(r.stencils);
            fail('');
          }
        })
        .catch((e) => {
          if (live) fail(message(e));
        })
        .finally(() => {
          if (live) find(false);
        });
    }, 300);
    return () => {
      live = false;
      clearTimeout(timer);
    };
  }, [tenant, query, selected]);
  async function select(row: Revision) {
    start(true);
    fail('');
    show(undefined);
    set(undefined);
    pick(row);
    edit('{}');
    try {
      const description = await catalogCall<Description>(tenant, 'describe', {
        id: row.id,
        serial: row.serial,
      });
      set(description);
      fill({});
    } catch (e) {
      fail(message(e));
    } finally {
      start(false);
    }
  }
  async function generate() {
    if (!selected || !spec?.generationAllowed || busy) return;
    start(true);
    fail('');
    show(undefined);
    try {
      let inputs;
      try {
        inputs = spec.pin
          ? JSON.parse(text)
          : Object.fromEntries(
              (spec.inputs ?? [])
                .filter((i) => !i.readOnly && Object.hasOwn(values, i.id) && values[i.id] !== '')
                .map((i) => {
                  const value = values[i.id]!;
                  return [
                    i.id,
                    i.type === 'number' ? Number(value) : i.type === 'boolean' ? value === 'true' : value,
                  ];
                }),
            );
      } catch {
        throw Error('入力値をJSONで指定してください。');
      }
      const args = {
        id: selected.id,
        serial: selected.serial,
        inputs,
        pin: spec.pin,
      };
      const preview = spec.pin
        ? await catalogCall<{ previewToken: string }>(tenant, 'preview', args)
        : undefined;
      const zip = await catalogCall<{ archiveBase64: string }>(tenant, 'generate', {
        ...args,
        previewToken: preview?.previewToken,
      });
      const bytes = Uint8Array.from(atob(zip.archiveBase64), (c) => c.charCodeAt(0));
      const { readPreview } = await import('../utils/preview');
      show({
        input: stamp,
        blob: new Blob([bytes], { type: 'application/zip' }),
        filename: selected.id.split('/').pop() + '-' + selected.serial + '.zip',
        files: readPreview(bytes),
      });
    } catch (e) {
      fail(message(e));
    } finally {
      start(false);
    }
  }
  return (
    <>
      {error && <p role="alert">{error}</p>}
      <div className="rv-catalog">
        {!selected ? (
          <>
            <input
              type="search"
              aria-label="公開版を検索"
              placeholder="ステンシルID・版番号"
              value={query}
              onChange={(e) => {
                find(true);
                list([]);
                search(e.target.value);
              }}
            />
            {rows.map((row) => (
              <button className="pm-btn" key={row.id + '@' + row.serial} onClick={() => select(row)}>
                {row.id}
                {'　'}
                {row.serial}
              </button>
            ))}
            {finding && <p role="status">公開版を取得中…</p>}
            {!finding && !rows.length && !error && <p>利用できる公開版はありません。</p>}
          </>
        ) : (
          <>
            <div className="rv-actions">
              <button
                className="pm-btn"
                disabled={busy}
                onClick={() => {
                  find(true);
                  list([]);
                  pick(undefined);
                  show(undefined);
                  fail('');
                }}
              >
                一覧へ戻る
              </button>
              <h2>
                {selected.id}
                {'　'}
                {selected.serial}
              </h2>
            </div>
            {spec && (
              <>
                {spec.pin && (
                  <details>
                    <summary>入力スキーマ</summary>
                    <pre>{JSON.stringify(spec.inputSchema, null, 2)}</pre>
                  </details>
                )}
                {spec.generationAllowed ? (
                  <>
                    {spec.pin ? (
                      <label>
                        入力値（JSON）
                        <textarea
                          rows={6}
                          value={text}
                          disabled={busy}
                          onChange={(e) => edit(e.target.value)}
                        />
                      </label>
                    ) : (
                      spec.inputs
                        ?.filter((i) => !i.readOnly)
                        .map((i) => {
                          const field = {
                            disabled: busy,
                            required: i.required && !i.hasDefault,
                            value: Object.hasOwn(values, i.id) ? values[i.id] : '',
                            onChange: (
                              e: React.ChangeEvent<
                                HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement
                              >,
                            ) => fill({ ...values, [i.id]: e.target.value }),
                          };
                          const options = i.type === 'boolean' ? ['true', 'false'] : i.options;
                          return (
                            <label key={i.id}>
                              {i.name || i.id}
                              {field.required ? '（必須）' : ''}
                              {options?.length ? (
                                <select {...field}>
                                  <option value="">{i.hasDefault ? '既定値' : '未選択'}</option>
                                  {options.map((option) => (
                                    <option key={option}>{option}</option>
                                  ))}
                                </select>
                              ) : i.type === 'textarea' ? (
                                <textarea {...field} />
                              ) : (
                                <input {...field} type={i.type === 'number' ? 'number' : 'text'} />
                              )}
                            </label>
                          );
                        })
                    )}
                    <button className="pm-btn pm-primary" disabled={busy} onClick={generate}>
                      生成
                    </button>
                  </>
                ) : (
                  <p>この版の生成権限または入力形式を確認してください。</p>
                )}
              </>
            )}
          </>
        )}
        {busy && <p role="status">処理中…</p>}
        {result && <GeneratedFiles archive={result} dirty={result.input !== stamp} busy={busy} />}
      </div>
    </>
  );
}
export function PublishedCatalog() {
  const tenant = useAuthStore((s) => s.currentTenant);
  const user = useAuthStore((s) => s.user);
  return (
    <div className="pm pm-admin rv">
      <div className="pm-head">
        <Link className="pm-ico" aria-label="ProMarkerへ戻る" to="/promarker">
          <ArrowLeft />
        </Link>
        <h1>
          公開カタログ <span>{tenant?.displayName}</span>
        </h1>
      </div>
      {tenant && user ? (
        <Catalog key={tenant.tenantId + ':' + user.userId} tenant={tenant.tenantId} />
      ) : (
        <p role="alert">テナントを選択してください。</p>
      )}
    </div>
  );
}
