import { useState } from 'react';
import { DiffViewer } from './DiffViewer';
import type { Files } from '../api/work';

type Leaf = { name: string; index: number };
function FileTree({ files, open }: { files: Leaf[]; open: (i: number) => void }) {
  const folders = new Map<string, Leaf[]>();
  const leaves: Leaf[] = [];
  for (const file of files) {
    const slash = file.name.indexOf('/');
    if (slash === -1) leaves.push(file);
    else {
      const folder = file.name.slice(0, slash);
      const group = folders.get(folder) ?? [];
      group.push({ name: file.name.slice(slash + 1), index: file.index });
      folders.set(folder, group);
    }
  }
  return (
    <>
      {[...folders].map(([name, group]) => (
        <details open key={name}>
          <summary>{name}</summary>
          <FileTree files={group} open={open} />
        </details>
      ))}
      {leaves.map(({ name, index }) => (
        <button key={index} onClick={() => open(index)}>
          {name}
        </button>
      ))}
    </>
  );
}

export function VersionChanges({
  before,
  after,
  from,
  to,
}: {
  before: Files;
  after: Files;
  from: string;
  to: string;
}) {
  const [split, compare] = useState(false);
  const paths = [...new Set([...Object.keys(before), ...Object.keys(after)])]
    .sort()
    .filter((p) => before[p] !== after[p]);
  if (!paths.length) return <p>変更はありません。</p>;
  function expand(i: number, open: boolean) {
    const file = document.getElementById('change-' + i) as HTMLDetailsElement | null;
    if (file) file.open = open;
    return file;
  }
  return (
    <>
      <div className="rv-actions">
        <h2>変更ファイル {paths.length}件</h2>
        <button className="pm-btn" aria-pressed={!split} onClick={() => compare(false)}>
          統合
        </button>
        <button className="pm-btn" aria-pressed={split} onClick={() => compare(true)}>
          左右比較
        </button>
        <button className="pm-btn" onClick={() => paths.forEach((_, i) => expand(i, true))}>
          すべて開く
        </button>
        <button className="pm-btn" onClick={() => paths.forEach((_, i) => expand(i, false))}>
          すべて閉じる
        </button>
      </div>
      <div className="rv-files">
        <nav aria-label="変更ファイル">
          <FileTree
            files={paths.map((name, index) => ({ name, index }))}
            open={(i) => expand(i, true)?.scrollIntoView({ block: 'start' })}
          />
        </nav>
        <div>
          {paths.map((path, i) => {
            const left = before[path] ?? '',
              right = after[path] ?? '';
            const large = left.length + right.length > 16000 || (left + right).split('\n').length > 500;
            return (
              <details open id={'change-' + i} key={path}>
                <summary>
                  {!(path in before) ? '追加' : !(path in after) ? '削除' : '変更'}
                  {'　'}
                  {path}
                </summary>
                {large ? (
                  <>
                    <b>{from}</b>
                    <pre>{left}</pre>
                    <b>{to}</b>
                    <pre>{right}</pre>
                  </>
                ) : (
                  <DiffViewer oldTitle="" newTitle="" oldValue={left} newValue={right} splitView={split} />
                )}
              </details>
            );
          })}
        </div>
      </div>
    </>
  );
}
