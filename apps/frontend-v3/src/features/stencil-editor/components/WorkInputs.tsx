import { useMemo, useState } from 'react';
import { parse } from 'yaml';
import type { Files } from '../api/work';

type Field = {
  id: string;
  name?: string;
  type: string;
  reference?: unknown;
  options?: { value: string; text: string }[];
  value?: unknown;
  validation?: { required?: boolean };
};
function choices(f: Field) {
  if (!Array.isArray(f.options)) return [];
  return f.options.filter((o) => typeof o?.value === 'string' && o.value !== '');
}
function fields(source: string) {
  try {
    if (source.length > 65536) return [];
    const { stencil } = parse(source, { maxAliasCount: 0 });
    if (!Array.isArray(stencil?.dataDomain) || !Array.isArray(stencil.dataElement)) return [];
    const inputs: Field[] = stencil.dataElement.map(({ id }: { id: string }) =>
      stencil.dataDomain.find((f: Field) => f.id === id),
    );
    if (
      !inputs.every(
        (f) =>
          typeof f?.id === 'string' &&
          ['text', 'string', 'textarea', 'number', 'boolean', 'select'].includes(f.type),
      )
    )
      return [];
    return inputs.filter((f) => !f.reference);
  } catch {
    return [];
  }
}

export function WorkInputs({
  files,
  value,
  change,
  busy,
}: {
  files: Files;
  value: string;
  change: (s: string) => void;
  busy: boolean;
}) {
  const [raw, toggle] = useState(false);
  const schema = files['stencil-settings.yml'] ?? '';
  const inputs = useMemo(() => fields(schema), [schema]);
  const values = useMemo(() => {
    try {
      const data = JSON.parse(value);
      if (
        !data ||
        Array.isArray(data) ||
        typeof data !== 'object' ||
        Object.values(data).some((v) => typeof v === 'object')
      )
        return null;
      if (Object.keys(data).some((k) => !inputs.find((f) => f.id === k))) return null;
      if (
        inputs.some(
          (f) =>
            f.type === 'select' &&
            Object.hasOwn(data, f.id) &&
            f.options?.length &&
            !choices(f).some((o) => o.value === data[f.id]),
        )
      )
        return null;
      return data;
    } catch {
      return null;
    }
  }, [value, inputs]);
  const available = !!values && !!inputs.length;
  function update(field: Field, text: string) {
    const next = { ...values };
    if (text === '') delete next[field.id];
    else
      Object.defineProperty(next, field.id, {
        value: field.type === 'boolean' ? text === 'true' : field.type === 'number' ? Number(text) : text,
        enumerable: true,
      });
    change(JSON.stringify(next, null, 2));
  }
  return (
    <>
      {inputs.length > 0 && (
        <div className="rv-actions">
          <button
            className="pm-btn"
            aria-pressed={!raw && available}
            disabled={!available}
            onClick={() => toggle(false)}
          >
            項目入力
          </button>
          <button className="pm-btn" aria-pressed={raw || !available} onClick={() => toggle(true)}>
            JSON 入力
          </button>
        </div>
      )}
      {raw || !available ? (
        <label>
          テスト入力（JSON）
          <textarea rows={6} disabled={busy} value={value} onChange={(e) => change(e.target.value)} />
        </label>
      ) : (
        inputs.map((f) => {
          const props = {
            value: Object.hasOwn(values, f.id) ? String(values[f.id]) : '',
            disabled: busy,
            onChange: (e: React.ChangeEvent<HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement>) =>
              update(f, e.target.value),
          };
          return (
            <label key={f.id}>
              {typeof f.name === 'string' ? f.name : f.id}
              {f.validation?.required === true && f.value == null ? '（必須）' : ''}
              {f.type === 'select' && choices(f).length > 0 ? (
                <select {...props}>
                  <option value="">{f.value != null ? '既定値' : '未選択'}</option>
                  {choices(f).map((o) => (
                    <option key={o.value} value={o.value}>
                      {typeof o.text === 'string' ? o.text : o.value}
                    </option>
                  ))}
                </select>
              ) : f.type === 'boolean' ? (
                <select {...props}>
                  <option value="">{f.value != null ? '既定値' : '未選択'}</option>
                  <option>true</option>
                  <option>false</option>
                </select>
              ) : f.type === 'textarea' ? (
                <textarea {...props} rows={3} />
              ) : (
                <input
                  type={f.type === 'number' ? 'number' : 'text'}
                  {...props}
                  placeholder={f.value != null ? '既定値を使用' : ''}
                />
              )}
            </label>
          );
        })
      )}
    </>
  );
}
