import { useEffect, useState } from 'react';
import { Dialog, DialogTitle, DialogContent, DialogDescription } from '@mirel/ui';
import { loadStencil } from '../api/stencil-editor-api';
import { DiffViewer } from './DiffViewer';
import type { StencilFile } from '../types';

type Props = { id: string; from: string; to: string; close: () => void };
export function RevisionDiff({ id, from, to, close }: Props) {
  const [pair, set] = useState<[StencilFile[], StencilFile[]]>();
  const [path, pick] = useState('');
  const [error, fail] = useState(false);
  useEffect(() => {
    let active = true;
    Promise.all([loadStencil(id, from), loadStencil(id, to)])
      .then(([a, b]) => {
        if (active) set([a.files, b.files]);
      })
      .catch(() => {
        if (active) fail(true);
      });
    return () => {
      active = false;
    };
  }, [id, from, to]);
  const [oldFiles, newFiles] = (pair ?? [[], []]).map(
    (files) => new Map(files.map((f) => [f.path, f.content])),
  );
  const paths = [...new Set([...(oldFiles?.keys() ?? []), ...(newFiles?.keys() ?? [])])].filter(
    (f) => oldFiles?.get(f) !== newFiles?.get(f),
  );
  const file = path || paths[0];
  return (
    <Dialog
      open
      onOpenChange={(v) => {
        if (!v) close();
      }}
    >
      <DialogContent className="pm-modal pm-diff">
        <DialogTitle>バージョンの比較</DialogTitle>
        <DialogDescription>
          {from} → {to} {paths.length} 件の変更
        </DialogDescription>
        {error ? (
          '版の読み込みに失敗しました。'
        ) : !pair ? (
          '比較中…'
        ) : !file ? (
          '変更はありません。'
        ) : (
          <>
            <select aria-label="変更されたファイル" value={file} onChange={(e) => pick(e.target.value)}>
              {paths.map((f) => (
                <option key={f} value={f}>
                  {!oldFiles?.has(f) ? '追加 ' : !newFiles?.has(f) ? '削除 ' : ''}
                  {f}
                </option>
              ))}
            </select>
            <DiffViewer
              oldTitle={from}
              newTitle={to}
              oldValue={oldFiles?.get(file) ?? ''}
              newValue={newFiles?.get(file) ?? ''}
              splitView={false}
            />
          </>
        )}
      </DialogContent>
    </Dialog>
  );
}
