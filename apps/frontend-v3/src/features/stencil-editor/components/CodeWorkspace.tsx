import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { Annotation, Compartment, EditorState, StateEffect, Transaction } from '@codemirror/state';
import { EditorView, keymap, getDefaultExtensions } from '@uiw/react-codemirror';
import { openSearchPanel, gotoLine } from '@codemirror/search';
import { undo, redo } from '@codemirror/commands';
import { Dialog, DialogHeader, DialogContent, DialogTitle } from '@mirel/ui';
import { vscodeDark, vscodeLight } from '@uiw/codemirror-theme-vscode';
import {
  AlertTriangle,
  Braces,
  ChevronRight,
  FileCode2,
  Folder,
  Keyboard,
  LockKeyhole,
  LockKeyholeOpen,
  Maximize2,
  Minimize2,
  PanelLeft,
  Redo2,
  Save,
  Search,
  Undo2,
  WrapText,
  X,
} from 'lucide-react';
import { useTheme } from '@/lib/hooks/useTheme';
import { parseDocument } from 'yaml';
import { language } from '../utils/codeLanguage';
import { settingsPath, type Files } from '../api/work';
import { WorkFiles } from './WorkFiles';
import type { ValidationError } from './ErrorPanel';
import './codeWorkspace.css';

type Props = {
  files: Files;
  baseline: Files;
  readOnly?: boolean;
  edit?: () => void;
  warning?: string;
  busy?: boolean;
  dirty?: boolean;
  change?: (files: Files) => void;
  save?: () => void;
  active: boolean;
};
const baseName = (path: string) => path.split('/').at(-1)!;
const icon = (path: string) => (path.endsWith('.ftl') ? <FileCode2 /> : <Braces />);
type TreeProps = {
  paths: string[];
  prefix?: string;
  current: string;
  pick: (path: string) => void;
  modified: (path: string) => boolean;
};
function Tree({ paths, prefix = '', ...props }: TreeProps) {
  const folders = new Set<string>();
  const leaves: string[] = [];
  for (const p of paths) {
    if (!p.startsWith(prefix)) continue;
    const slash = p.indexOf('/', prefix.length);
    if (slash < 0) leaves.push(p);
    else folders.add(p.slice(prefix.length, slash + 1));
  }
  return (
    <>
      {[...folders].sort().map((dir) => (
        <details open key={dir}>
          <summary>
            <ChevronRight />
            <Folder />
            {dir.slice(prefix.length, -1)}
          </summary>
          <div>
            <Tree paths={paths} prefix={dir} {...props} />
          </div>
        </details>
      ))}
      {leaves.sort().map((p) => (
        <button
          type="button"
          key={p}
          title={p}
          aria-pressed={p === props.current}
          onClick={() => props.pick(p)}
        >
          {icon(p)}
          <span>{baseName(p)}</span>
          {props.modified(p) && <i aria-label="未保存" />}
        </button>
      ))}
    </>
  );
}
function variables(text: string) {
  try {
    const items = parseDocument(text).toJS({ maxAliasCount: 0 })?.stencil?.dataElement;
    return Array.isArray(items) ? items.flatMap((f) => (typeof f?.id === 'string' ? [f.id] : [])) : [];
  } catch {
    return [];
  }
}

function navigateFiles(e: React.KeyboardEvent<HTMLElement>) {
  const node = e.target as HTMLElement;
  const rows = Array.from(e.currentTarget.querySelectorAll<HTMLElement>('summary,button')).filter(
    (el) => el.getClientRects().length,
  );
  const index = rows.indexOf(node);
  if (index < 0 || !e.key.startsWith('Arrow')) return;
  e.preventDefault();
  if (e.key === 'ArrowDown') rows[index + 1]?.focus();
  if (e.key === 'ArrowUp') rows[index - 1]?.focus();
  const folder = node.closest('details');
  if (e.key === 'ArrowRight' && node.tagName === 'SUMMARY' && folder) {
    if (folder.open) rows[index + 1]?.focus();
    else folder.open = true;
  }
  if (e.key === 'ArrowLeft' && folder) {
    if (node.tagName !== 'SUMMARY') folder.querySelector('summary')?.focus();
    else if (folder.open) folder.open = false;
    else folder.parentElement?.closest('details')?.querySelector('summary')?.focus();
  }
}

function Shortcuts({ readOnly, close }: { readOnly: boolean; close: () => void }) {
  const mod = /Mac|iPhone|iPad/.test(navigator.platform) ? '⌘' : 'Ctrl';
  const keys = [
    ...(!readOnly
      ? [
          ['作業版を保存', mod + ' + S'],
          ['編集と参照を切り替え', mod + ' + E'],
          ['元に戻す', mod + ' + Z'],
          ['やり直す', mod + ' + Shift + Z'],
          ['入力候補', 'Ctrl + Space'],
        ]
      : []),
    ['検索', mod + ' + F'],
    ['行へ移動', mod + ' + G'],
    ['ファイルツリー', mod + ' + B'],
    ['ファイルを選択', '↑ ↓ Enter'],
    ['フォルダーを開閉', '← →'],
    ['全画面表示', 'F11'],
    ['全画面を終了', 'Esc'],
  ];
  return (
    <Dialog
      open
      onOpenChange={(v) => {
        if (!v) close();
      }}
    >
      <DialogContent className="max-w-md bg-surface">
        <DialogHeader>
          <DialogTitle>キーボードショートカット</DialogTitle>
        </DialogHeader>
        <dl className="space-y-2 text-sm">
          {keys.map(([label, key]) => (
            <div className="flex justify-between" key={label}>
              <dt>{label}</dt>
              <dd>
                <kbd>{key}</kbd>
              </dd>
            </div>
          ))}
        </dl>
      </DialogContent>
    </Dialog>
  );
}

const narrow = '(max-width: 1200px)';
const mobile = '(max-width: 700px)';
const locked = new Compartment();
const wrapping = new Compartment();
type Buffer = { state: EditorState; top: number; left: number };
export function CodeWorkspace(props: Props) {
  const { files, baseline, busy = false, dirty, active } = props;
  const [viewing, lock] = useState(false);
  const readOnly = !!props.readOnly || viewing;
  const paths = Object.keys(files);
  const initial = paths.includes(settingsPath) ? settingsPath : paths[0]!;
  const [selected, pick] = useState(initial);
  const path = paths.includes(selected) ? selected : initial;
  const [tabs, setTabs] = useState([initial]);
  const [wide, expand] = useState(false);
  const [tree, display] = useState(() => !window.matchMedia?.(narrow).matches);
  const [wrap, fold] = useState(() => window.matchMedia?.(mobile).matches ?? false);
  useEffect(() => {
    const compact = window.matchMedia?.(narrow);
    const phone = window.matchMedia?.(mobile);
    const resize = () => display(!compact?.matches);
    const reflow = () => fold(!!phone?.matches);
    compact?.addEventListener('change', resize);
    phone?.addEventListener('change', reflow);
    return () => {
      compact?.removeEventListener('change', resize);
      phone?.removeEventListener('change', reflow);
    };
  }, []);
  const [shortcuts, help] = useState(false);
  const [issues, report] = useState<ValidationError[]>([]);
  const [problems, toggle] = useState(false);
  const [pos, position] = useState('1 行 1 列');
  const mount = useRef<HTMLDivElement>(null);
  const editor = useRef<EditorView | null>(null);
  const cache = useRef(new Map<string, Buffer>());
  const removed = useRef(new Set<string>());
  const live = useRef(props);
  const { isDark } = useTheme();
  const text = files[path] ?? '';
  const modified = (key: string) => files[key] !== baseline[key];
  const open = (file: string) => {
    pick(file);
    setTabs((old) => (old.includes(file) ? old : [...old, file]));
    if (window.matchMedia?.(narrow).matches) display(false);
    requestAnimationFrame(() => editor.current?.focus());
  };
  useLayoutEffect(() => {
    live.current = props;
  });
  useLayoutEffect(() => {
    const holder = mount.current;
    if (!holder || !path) return;
    const buffers = cache.current;
    const discarded = removed.current;
    discarded.delete(path);
    const saved = buffers.get(path);
    const current = live.current.files[path]!;
    const update = (s: EditorState) => {
      const cursor = s.selection.main.head;
      const line = s.doc.lineAt(cursor);
      position(line.number + ' 行 ' + (cursor - line.from + 1) + ' 列');
    };
    report([]);
    toggle(false);
    const extensions = [
      getDefaultExtensions({
        theme: isDark ? vscodeDark : vscodeLight,
        readOnly,
        editable: !readOnly,
      }),
      EditorView.contentAttributes.of({ 'aria-label': path, spellcheck: 'false', 'aria-multiline': 'true' }),
      EditorState.transactionFilter.of((tr) =>
        tr.docChanged && live.current.busy && !tr.annotation(sync) ? [] : tr,
      ),
      EditorState.phrases.of({
        Find: '検索',
        Replace: '置換',
        next: '次へ',
        previous: '前へ',
        all: 'すべて',
        'match case': '大文字・小文字',
        regexp: '正規表現',
        'by word': '単語単位',
        replace: '置換',
        'replace all': 'すべて置換',
        'Go to line': '行へ移動',
        go: '移動',
        close: '閉じる',
      }),
      language(path, () => variables(live.current.files[settingsPath] ?? ''), report),
      locked.of([]),
      wrapping.of([]),
      keymap.of([{ key: 'Mod-Shift-f', run: openSearchPanel }]),
      EditorView.updateListener.of((u) => {
        if (u.selectionSet || u.docChanged) update(u.state);
        if (u.docChanged && u.transactions.some((t) => !t.annotation(sync))) {
          const latest = live.current;
          if (!latest.busy && !latest.readOnly)
            latest.change?.({ ...latest.files, [path]: u.state.sliceDoc() });
        }
      }),
    ];
    const state =
      saved?.state.update({ effects: StateEffect.reconfigure.of(extensions) }).state ??
      EditorState.create({ doc: current, extensions });
    const view = new EditorView({ state, parent: holder });
    editor.current = view;
    if (saved) {
      view.scrollDOM.scrollTop = saved.top;
      view.scrollDOM.scrollLeft = saved.left;
    }
    update(view.state);
    return () => {
      if (Object.hasOwn(live.current.files, path) && !discarded.has(path))
        buffers.set(path, {
          state: view.state,
          top: view.scrollDOM.scrollTop,
          left: view.scrollDOM.scrollLeft,
        });
      view.destroy();
      editor.current = null;
    };
  }, [path, readOnly, isDark]);
  useLayoutEffect(() => {
    editor.current?.dispatch({
      effects: [
        locked.reconfigure(busy ? EditorState.readOnly.of(true) : []),
        wrapping.reconfigure(wrap ? EditorView.lineWrapping : []),
      ],
    });
  }, [busy, wrap, path, readOnly, isDark]);
  useLayoutEffect(() => {
    const view = editor.current;
    if (!view) return;
    if (view.state.sliceDoc() !== text) {
      const head = Math.min(view.state.selection.main.head, text.length);
      view.dispatch({
        changes: { from: 0, to: view.state.doc.length, insert: text },
        selection: { anchor: head },
        annotations: [sync.of(true), Transaction.addToHistory.of(false)],
      });
    }
  }, [text, path]);
  useLayoutEffect(() => {
    if (!active) return;
    editor.current?.requestMeasure();
    mount.current?.parentElement
      ?.querySelector('[aria-selected=true]')
      ?.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }, [active, path, tree, wide]);
  useEffect(() => {
    if (!active) return;
    const hotkey = (event: KeyboardEvent) => {
      if (document.querySelector('[role=dialog]') || event.isComposing) return;
      if (event.key === 'F11') {
        event.preventDefault();
        expand((v) => !v);
      }
      if (
        event.key === 'Escape' &&
        wide &&
        !event.defaultPrevented &&
        !mount.current?.querySelector('.cm-panel,.cm-tooltip-autocomplete')
      )
        expand(false);
      if (!(event.ctrlKey || event.metaKey)) return;
      if (event.key.toLowerCase() === 'e' && (!live.current.readOnly || live.current.edit)) {
        event.preventDefault();
        if (live.current.busy) return;
        if (live.current.readOnly) live.current.edit?.();
        else lock((v) => !v);
      }
      if (event.key.toLowerCase() === 's' && !live.current.readOnly) {
        event.preventDefault();
        if (!viewing && live.current.dirty && !live.current.busy) live.current.save?.();
      }
      if (event.key.toLowerCase() === 'b') {
        event.preventDefault();
        display((v) => !v);
      }
      if (event.key.toLowerCase() === 'g' && !mount.current?.querySelector('.cm-search') && editor.current) {
        event.preventDefault();
        gotoLine(editor.current);
      }
    };
    window.addEventListener('keydown', hotkey, true);
    return () => window.removeEventListener('keydown', hotkey, true);
  }, [active, wide, viewing]);
  function restructure(next: Files, file: string) {
    if (!Object.hasOwn(next, path)) {
      cache.current.delete(path);
      removed.current.add(path);
    }
    setTabs((t) => t.filter((k) => Object.hasOwn(next, k)));
    open(file);
    props.change?.(next);
  }
  function close(file: string) {
    const rest = tabs.filter((t) => t !== file);
    if (path === file) pick(rest[Math.max(0, tabs.indexOf(file) - 1)] ?? initial);
    setTabs(rest);
  }
  function run(command: (view: EditorView) => boolean) {
    if (editor.current) {
      editor.current.focus();
      command(editor.current);
    }
  }
  if (!path) return <p>ファイルがありません。</p>;
  return (
    <div className={'cw' + (wide ? ' cw-wide' : '') + (tree ? ' cw-tree-open' : '')} hidden={!active}>
      {shortcuts && <Shortcuts readOnly={!!props.readOnly} close={() => help(false)} />}
      <div className="cw-tools">
        <button
          title="ファイルツリー (⌘ / Ctrl+B)"
          aria-label="ファイルツリー"
          aria-pressed={tree}
          onClick={() => display(!tree)}
        >
          <PanelLeft />
        </button>
        <strong title={path}>{path}</strong>
        {!readOnly && (
          <>
            <button title="元に戻す" disabled={busy} onClick={() => run(undo)}>
              <Undo2 />
            </button>
            <button title="やり直す" disabled={busy} onClick={() => run(redo)}>
              <Redo2 />
            </button>
          </>
        )}
        <button title={readOnly ? '検索' : '検索・置換'} onClick={() => run(openSearchPanel)}>
          <Search />
        </button>
        <button title="行の折り返し" aria-pressed={wrap} onClick={() => fold(!wrap)}>
          <WrapText />
        </button>
        <button title={wide ? '全画面を終了' : '全画面表示'} onClick={() => expand(!wide)}>
          {wide ? <Minimize2 /> : <Maximize2 />}
        </button>
        {!readOnly && (
          <button
            className="cw-save"
            title="作業版を保存"
            aria-label="保存"
            disabled={!dirty || busy}
            onClick={props.save}
          >
            <Save />
            保存
          </button>
        )}
      </div>
      {wide && props.warning && (
        <div className="cw-warning" role="alert">
          {props.warning}
        </div>
      )}
      <div className="cw-body">
        {tree && (
          <div className="cw-files">
            <nav aria-label="ファイルツリー" onKeyDown={navigateFiles}>
              <Tree paths={paths} current={path} pick={open} modified={modified} />
            </nav>
            {!readOnly && <WorkFiles key={path} files={files} path={path} busy={busy} update={restructure} />}
          </div>
        )}
        <div className="cw-main">
          <div className="cw-tabs" role="tablist" aria-label="開いているファイル">
            {tabs
              .filter((f) => Object.hasOwn(files, f))
              .map((f) => (
                <div key={f}>
                  <button role="tab" aria-selected={path === f} title={f} onClick={() => open(f)}>
                    {icon(f)}
                    {baseName(f)}
                    {modified(f) && <i aria-label="未保存" />}
                  </button>
                  {tabs.length > 1 && (
                    <button aria-label={f + ' を閉じる'} onClick={() => close(f)}>
                      <X />
                    </button>
                  )}
                </div>
              ))}
          </div>
          <div ref={mount} className="cw-code" />
          {problems && issues.length > 0 && (
            <div className="cw-issues">
              {issues.map((e, i) => (
                <button
                  key={i}
                  onClick={() => {
                    const view = editor.current;
                    if (!view) return;
                    const line = view.state.doc.line(
                      Math.max(1, Math.min(e.line ?? 1, view.state.doc.lines)),
                    );
                    view.dispatch({ selection: { anchor: line.from }, scrollIntoView: true });
                    view.focus();
                  }}
                >
                  {e.line ?? 1} 行 {e.message}
                </button>
              ))}
            </div>
          )}
          <div className="cw-status">
            <button disabled={!issues.length} aria-expanded={problems} onClick={() => toggle(!problems)}>
              <AlertTriangle />
              問題 {issues.length}
            </button>
            <button title="キーボードショートカット" onClick={() => help(true)}>
              <Keyboard />
            </button>
            {!props.readOnly && (
              <button
                title={viewing ? '編集を再開' : '参照に切り替え'}
                disabled={busy}
                onClick={() => lock((v) => !v)}
              >
                {viewing ? <LockKeyhole /> : <LockKeyholeOpen />}
              </button>
            )}
            <span>
              {readOnly
                ? '参照'
                : busy
                  ? '処理中'
                  : modified(path)
                    ? '未保存'
                    : wide && !dirty
                      ? '保存済み'
                      : ''}
            </span>
            <button title="行へ移動" onClick={() => run(gotoLine)}>
              {pos}
            </button>
            <span>
              {path.endsWith('.ftl')
                ? 'FreeMarker'
                : path.endsWith('.json')
                  ? 'JSON'
                  : path.endsWith('.yml')
                    ? 'YAML'
                    : 'テキスト'}
            </span>
          </div>
        </div>
      </div>
    </div>
  );
}
const sync = Annotation.define<boolean>();
