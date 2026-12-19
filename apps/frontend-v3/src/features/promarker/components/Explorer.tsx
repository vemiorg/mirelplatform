import { TagFilter, TagList } from './Tags';
import { tagsOf } from '../utils/tags';
import { views, type useExplorer } from '../hooks/useExplorer';
import {
  Star,
  Folder,
  ChevronRight,
  Search,
  FolderOpen,
  Clock3,
  Layers3,
  X,
  List,
  ArrowLeft,
  FolderTree,
} from 'lucide-react';
import type { StencilListItem } from '@/features/stencil-editor/types';
import type { Catalog } from '../hooks/useCatalog';
import { iconKey, getUseCasePath } from '../utils/catalog';

import { useLayoutEffect, useRef, useState } from 'react';
import { isBundledIcon } from '../utils/bundledIcon';
import { icons } from '../utils/icons';
export function Glyph({ name }: { name: string }) {
  const [failed, setFailed] = useState('');
  if (failed !== name && isBundledIcon(name)) {
    return (
      <span className="pm-glyph" data-icon="bundled">
        <img alt="" src={name} onError={() => setFailed(name)} />
      </span>
    );
  }
  const Icon = Object.hasOwn(icons, name) ? icons[name as keyof typeof icons] : icons.code;
  return (
    <span className="pm-glyph" data-icon={Object.hasOwn(icons, name) ? name : 'code'}>
      <Icon size={19} />
    </span>
  );
}
export function Favorite({ catalog, item }: { catalog: Catalog; item: StencilListItem }) {
  const selected = catalog.stars.includes(item.id);
  const label = selected ? 'お気に入りから解除' : 'お気に入りに追加';
  return (
    <button
      className="pm-ico pm-favorite"
      title={label}
      aria-label={item.name + 'を' + label}
      aria-pressed={selected}
      onClick={() => catalog.update('stars', item.id)}
    >
      <Star size={16} fill={selected ? 'currentColor' : 'none'} />
    </button>
  );
}

export function Explorer({
  catalog,
  selected,
  onSelect,
  onlyPublished,
  onPublishedFilter,
  disabled,
  filters,
}: {
  filters: ReturnType<typeof useExplorer>;
  catalog: Catalog;
  selected?: string;
  onSelect: (item: StencilListItem) => void;
  disabled: boolean;
  onlyPublished?: boolean;
  onPublishedFilter?: (active: boolean) => void;
}) {
  const { path, setPath, q, search, tab, choose, items, folders, tags, setTags, options } = filters;
  const results = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    const panel = results.current;
    if (!panel) return;
    const active = panel.querySelector<HTMLElement>('[data-active="true"]');
    if (!active) {
      panel.scrollTop = 0;
      return;
    }
    const offset = active.getBoundingClientRect().top - panel.getBoundingClientRect().top;
    if (offset < 0 || offset + active.offsetHeight > panel.clientHeight)
      panel.scrollTop += offset - (panel.clientHeight - active.offsetHeight) / 2;
  }, [selected, tab, path, q, catalog.status]);
  const modeIcons = { 用途別: FolderTree, 一覧: List, お気に入り: Star, 最近使用: Clock3 };
  const Empty = q.trim() ? Search : tab === '用途別' ? FolderOpen : modeIcons[tab];
  return (
    <aside className="pm-box pm-explorer" aria-label="ステンシルエクスプローラー">
      <div className="pm-find">
        <h2>
          <Layers3 size={17} />
          ステンシル
          <span className="pm-count">{filters.count}</span>
        </h2>
        {onPublishedFilter && (catalog.versions?.catalog || onlyPublished) && (
          <button
            className="pm-btn pm-filter-published"
            aria-pressed={onlyPublished}
            onClick={() => onPublishedFilter(!onlyPublished)}
          >
            公開版のみ
          </button>
        )}
        <div className="pm-search">
          <Search size={16} />
          <input
            aria-label="ステンシルを検索"
            placeholder={
              tab === '用途別' && path.length ? path.at(-1) + ' 内を検索' : '用途・名前・説明で検索'
            }
            value={q}
            onChange={(e) => search(e.target.value)}
          />
          {q && (
            <button aria-label="検索をクリア" onClick={() => search('')}>
              <X size={16} />
            </button>
          )}
        </div>
      </div>
      <div className="pm-tabs" role="group" aria-label="表示切り替え">
        {views.map((name) => {
          const Icon = modeIcons[name];
          return (
            <button key={name} aria-pressed={name === tab} onClick={() => choose(name)}>
              <Icon size={15} />
              {name}
            </button>
          );
        })}
      </div>
      <TagFilter options={options} tags={tags} setTags={setTags} />
      {catalog.status === 'loading' ? (
        <p>読み込み中…</p>
      ) : catalog.status === 'failed' ? (
        <button className="pm-btn" onClick={catalog.refresh}>
          一覧を再取得
        </button>
      ) : (
        <>
          {tab === '用途別' && path.length > 0 && (
            <nav className="pm-crumb" aria-label="用途の階層">
              <button className="pm-ico" aria-label="一つ上の階層" onClick={() => setPath(path.slice(0, -1))}>
                <ArrowLeft />
              </button>
              <button onClick={() => setPath([])}>すべての用途</button>
              {path.map((name, i) => (
                <span key={i}>
                  <ChevronRight size={12} />
                  {i === path.length - 1 ? (
                    <strong aria-current="page">{name}</strong>
                  ) : (
                    <button onClick={() => setPath(path.slice(0, i + 1))}>{name}</button>
                  )}
                </span>
              ))}
            </nav>
          )}
          <div className="pm-results" ref={results}>
            {folders.map(({ name, count, preview }) => (
              <button className="pm-folder" key={name} onClick={() => setPath([...path, name])}>
                <Folder size={20} />
                <span>
                  {name}
                  <small>{preview}</small>
                </span>
                <small className="pm-count">{count}</small>
                <ChevronRight size={14} />
              </button>
            ))}
            {items.map((item) => (
              <div className="pm-entry" data-active={selected === item.id} key={item.id}>
                <button
                  className="pm-pick"
                  title={item.description || item.name}
                  disabled={disabled}
                  onClick={() => onSelect(item)}
                  aria-pressed={selected === item.id}
                >
                  <Glyph name={iconKey(item)} />
                  <span>
                    <strong>{item.name}</strong>
                    {item.published && item.name !== item.published.id && <small>{item.published.id}</small>}
                    <small>
                      {item.published ? '公開版　' + item.latestSerial : getUseCasePath(item).join(' / ')}
                    </small>
                    <TagList tags={tagsOf(item)} />
                    <span className="pm-desc">{item.description}</span>
                  </span>
                </button>
                <Favorite item={item} catalog={catalog} />
              </div>
            ))}
          </div>
          {!folders.length && !items.length && (
            <div className="pm-empty" role="status">
              <Empty size={29} strokeWidth={1.5} />
              {q.trim() ? '検索結果 0 件' : '0 件'}
              <button
                className="pm-btn"
                onClick={() => {
                  search('');
                  if (tags.length) setTags([]);
                  else if (!q.trim()) choose('一覧');
                }}
              >
                {tags.length ? '絞り込みを解除' : q.trim() ? '検索をクリア' : '一覧へ'}
              </button>
            </div>
          )}
        </>
      )}
    </aside>
  );
}
