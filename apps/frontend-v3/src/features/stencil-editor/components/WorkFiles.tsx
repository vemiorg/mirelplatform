import { useState } from 'react';
import type { Files } from '../api/work';

export function WorkFiles({
  files,
  path,
  busy,
  update,
}: {
  files: Files;
  path: string;
  busy: boolean;
  update: (files: Files, path: string) => void;
}) {
  const [mode, setMode] = useState<'追加' | '名前を変更'>();
  const [name, rename] = useState('');
  const [error, fail] = useState('');
  const required = path === 'stencil-settings.yml';
  function submit() {
    const key = name.trim();
    const parts = key.split('/');
    if (
      key !== 'schema.json' &&
      (!/^files\/.+\.ftl$/.test(key) || parts.some((p) => !p || p.startsWith('.') || /[\\:]/.test(p)))
    ) {
      fail('files/ 以下の .ftl ファイルか schema.json を指定してください。');
      return;
    }
    const normalized = (s: string) => s.normalize('NFKC').toLowerCase();
    if (Object.keys(files).some((f) => normalized(key) === normalized(f))) {
      fail('同名のファイルがあります。');
      return;
    }
    const next = { ...files, [key]: mode === '追加' ? '' : files[path]! };
    if (mode !== '追加') delete next[path];
    update(next, key);
    setMode(undefined);
  }
  return mode ? (
    <form
      className="rv-actions"
      onSubmit={(e) => {
        e.preventDefault();
        submit();
      }}
    >
      <label>
        ファイル名
        <input
          autoFocus
          required
          disabled={busy}
          value={name}
          placeholder="files/order.txt.ftl"
          onChange={(e) => {
            rename(e.target.value);
            fail('');
          }}
        />
      </label>
      <button className="pm-btn pm-primary" disabled={busy} type="submit">
        {mode}
      </button>
      <button type="button" className="pm-btn" onClick={() => setMode(undefined)}>
        キャンセル
      </button>
      {error && <p role="alert">{error}</p>}
    </form>
  ) : (
    <div className="rv-actions">
      <button
        className="pm-btn"
        disabled={busy}
        onClick={() => {
          rename('files/');
          fail('');
          setMode('追加');
        }}
      >
        ファイルを追加
      </button>
      {!required && (
        <>
          <button
            className="pm-btn"
            disabled={busy}
            onClick={() => {
              rename(path);
              fail('');
              setMode('名前を変更');
            }}
          >
            名前を変更
          </button>
          <button
            className="pm-btn"
            disabled={busy}
            onClick={() => {
              if (window.confirm(path + ' を作業版から削除しますか？')) {
                const next = { ...files };
                delete next[path];
                update(next, 'stencil-settings.yml');
              }
            }}
          >
            削除
          </button>
        </>
      )}
    </div>
  );
}
