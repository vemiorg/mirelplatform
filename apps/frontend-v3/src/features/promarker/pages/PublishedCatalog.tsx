import { useEffect, useState } from 'react';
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
    validation?: {
      required?: boolean;
      minimum?: number;
      maximum?: number;
      minLength?: number;
      maxLength?: number;
    };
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

export function PublishedForm({
  tenant,
  selected,
  back,
  generated,
}: {
  tenant: string;
  selected: Revision;
  back: () => void;
  generated: () => void;
}) {
  const [spec, set] = useState<Description>();
  const [text, edit] = useState('{}');
  const [values, fill] = useState<Record<string, string>>({});
  const stamp = spec?.pin ? text : JSON.stringify(values);
  const [result, show] = useState<Archive>();
  const [busy, start] = useState(true);
  const [error, fail] = useState('');
  useEffect(() => {
    let active = true;
    const timer = setTimeout(() => {
      catalogCall<Description>(tenant, 'describe', { id: selected.id, serial: selected.serial })
        .then((d) => {
          if (active) set(d);
        })
        .catch((e) => {
          if (active) fail(message(e));
        })
        .finally(() => {
          if (active) start(false);
        });
    }, 0);
    return () => {
      active = false;
      clearTimeout(timer);
    };
  }, [tenant, selected.id, selected.serial]);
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
      generated();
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
        <div className="rv-actions">
          <button className="pm-btn" disabled={busy} onClick={back}>
            一覧へ戻る
          </button>
          <h2>{selected.id}</h2>
          <strong>
            公開版{'　'}
            {selected.serial}
          </strong>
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
              <form
                className="rv-inputs"
                onSubmit={(e) => {
                  e.preventDefault();
                  void generate();
                }}
              >
                {spec.pin ? (
                  <label>
                    入力値（JSON）
                    <textarea rows={6} value={text} disabled={busy} onChange={(e) => edit(e.target.value)} />
                  </label>
                ) : (
                  spec.inputs
                    ?.filter((i) => !i.readOnly)
                    .map((i) => {
                      const field = {
                        disabled: busy,
                        required: i.validation?.required && !i.hasDefault,
                        min: i.validation?.minimum,
                        max: i.validation?.maximum,
                        minLength: i.validation?.minLength,
                        maxLength: i.validation?.maxLength,
                        value: Object.hasOwn(values, i.id) ? values[i.id] : '',
                        onChange: (
                          e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>,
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
                <button className="pm-btn pm-primary" disabled={busy} type="submit">
                  生成
                </button>
              </form>
            ) : (
              <p>この版の生成権限または入力形式を確認してください。</p>
            )}
          </>
        )}
        {busy && <p role="status">処理中…</p>}
        {result && <GeneratedFiles archive={result} dirty={result.input !== stamp} busy={busy} />}
      </div>
    </>
  );
}
