import { useState } from 'react';
import CodeMirror from '@uiw/react-codemirror';
import { vscodeDark } from '@uiw/codemirror-theme-vscode';
import { java } from '@codemirror/lang-java';
import { yaml } from '@codemirror/lang-yaml';
import { html } from '@codemirror/lang-html';
import { DiffViewer } from '@/features/stencil-editor/components/DiffViewer';
import {
  GitCompareArrows,
  Copy,
  Download,
  FileCode2,
  Maximize2,
  Minimize2,
  FolderTree,
  Check,
} from 'lucide-react';
import type { PreviewFile } from '../utils/preview';
import { toast } from '@mirel/ui';

function download(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 30000);
}

export type Archive = { blob: Blob; filename: string; files: PreviewFile[]; input: string };
export function GeneratedFiles({
  archive,
  dirty,
  busy,
  previous,
}: {
  archive: Archive;
  dirty: boolean;
  busy: boolean;
  previous?: PreviewFile[];
}) {
  const [index, set] = useState(0);
  const [wide, expand] = useState(false);
  const [copied, copy] = useState(false);
  const { blob, filename, files } = archive;
  const blocked = dirty || busy;
  const file = files[index];
  const text = file?.text;
  const [compare, diff] = useState(false);
  const before = previous?.find((f) => f.path === file?.path)?.text;
  const canCompare = before != null && text != null && text.length + before.length < 50000;
  const ext = file?.path.split('.').pop();
  const modes =
    ext === 'java'
      ? [java()]
      : ext === 'yaml' || ext === 'yml'
        ? [yaml()]
        : ext === 'html' || ext === 'xml'
          ? [html()]
          : [];
  const save = async () => {
    try {
      await navigator.clipboard.writeText(text ?? '');
      copy(true);
      setTimeout(() => copy(false), 1600);
    } catch {
      toast({ title: 'コピーできませんでした', variant: 'destructive' });
    }
  };
  return (
    <section
      className={'pm-output pm-box' + (wide ? ' pm-wide' : '')}
      onKeyDown={(e) => {
        if (e.key === 'Escape') expand(false);
      }}
    >
      <div className="pm-tools">
        <h2 aria-live="polite">
          <FileCode2 size={17} />
          生成ファイル
        </h2>
        {files.length > 0 && <span className="pm-count">{files.length} 件</span>}
        <button
          className="pm-btn pm-primary pm-download"
          data-testid="download-zip-btn"
          onClick={() => download(blob, filename)}
          disabled={blocked}
        >
          <Download size={15} /> ZIP をダウンロード
        </button>
        <button className="pm-ico" title={wide ? '元のサイズ' : '拡大'} onClick={() => expand(!wide)}>
          {wide ? <Minimize2 /> : <Maximize2 />}
        </button>
      </div>
      {dirty && <p role="status">入力が変更されています。</p>}
      {file ? (
        <div className="pm-source">
          <div>
            <FolderTree size={16} />
            <select
              aria-label="生成ファイル"
              value={index}
              onChange={(e) => {
                set(Number(e.target.value));
                copy(false);
                diff(false);
              }}
            >
              {files.map((f, i) => (
                <option key={f.path} value={i}>
                  {f.path.split('/').pop()}
                </option>
              ))}
            </select>
            {canCompare && (
              <button
                className="pm-ico"
                title="前回との差分"
                aria-pressed={compare}
                onClick={() => diff(!compare)}
              >
                <GitCompareArrows />
              </button>
            )}
            <button
              className="pm-ico"
              title="このファイルを保存"
              disabled={blocked || text == null}
              onClick={() =>
                download(
                  new Blob([text ?? ''], { type: 'text/plain;charset=utf-8' }),
                  file.path.split('/').pop() || 'file.txt',
                )
              }
            >
              <Download />
            </button>
            <button className="pm-ico" title="コピー" disabled={blocked || text == null} onClick={save}>
              {copied ? <Check /> : <Copy />}
            </button>
          </div>
          <small>{file.path}</small>
          {text == null ? (
            <p>このファイルは ZIP で確認してください。</p>
          ) : compare && canCompare ? (
            <div className="pm-delta">
              <DiffViewer
                oldValue={before}
                newValue={text}
                oldTitle="前回"
                newTitle="今回"
                splitView={false}
              />
            </div>
          ) : (
            <CodeMirror
              key={file.path}
              value={text}
              readOnly
              editable={false}
              theme={vscodeDark}
              extensions={modes}
              height={wide ? 'calc(100dvh - 222px)' : 'clamp(305px,48dvh,760px)'}
            />
          )}
        </div>
      ) : (
        <p>プレビュー対象外です。ZIP を保存して内容を確認してください。</p>
      )}
    </section>
  );
}
