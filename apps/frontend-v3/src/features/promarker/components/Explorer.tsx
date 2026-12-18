import type { useExplorer } from '../hooks/useExplorer';
import { Star, Folder, ChevronRight, Search, FolderOpen, Clock3, Layers3, X } from 'lucide-react';
import type { StencilListItem } from '@/features/stencil-editor/types';
import type { Catalog } from '../hooks/useCatalog';
import { iconKey, getUseCasePath } from '../utils/catalog';

import { icons } from '../utils/icons';
export function Glyph({ name }: { name: string }) {
  const Icon = Object.hasOwn(icons, name) ? icons[name as keyof typeof icons] : icons.code;
  return (
    <span className="pm-glyph" data-icon={name}>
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
  disabled,
  filters,
}: {
  filters: ReturnType<typeof useExplorer>;
  catalog: Catalog;
  selected?: string;
  onSelect: (item: StencilListItem) => void;
  disabled: boolean;
}) {
  const { path, setPath, q, search, tab, choose, items, folders } = filters;
  return (
    <aside className="pm-box pm-explorer" aria-label="ステンシルエクスプローラー">
      <h2>
        <Layers3 size={17} />
        ステンシル<span className="pm-count">{catalog.stencils.length}</span>
      </h2>
      <div className="pm-search">
        <Search size={16} />
        <input
          aria-label="ステンシルを検索"
          placeholder="用途・名前・説明で検索"
          value={q}
          onChange={(e) => search(e.target.value)}
        />
        {q && (
          <button aria-label="検索をクリア" onClick={() => search('')}>
            <X size={16} />
          </button>
        )}
      </div>
      <div className="pm-tabs">
        {['すべて', 'お気に入り', '最近使用'].map((name, i) => (
          <button
            key={name}
            aria-pressed={name === tab}
            onClick={() => {
              choose(name);
              setPath([]);
            }}
          >
            {i === 1 ? <Star size={13} /> : i === 2 ? <Clock3 size={13} /> : null}
            {name}
          </button>
        ))}
      </div>
      {catalog.status === 'loading' ? (
        <p>読み込み中…</p>
      ) : catalog.status === 'failed' ? (
        <button className="pm-btn" onClick={catalog.refresh}>
          一覧を再取得
        </button>
      ) : (
        <>
          {tab === 'すべて' && (
            <>
              <div className="pm-crumb">
                <button onClick={() => setPath([])}>用途から探す</button>
                {path.map((name, i) => (
                  <span key={i}>
                    <ChevronRight size={12} />
                    <button onClick={() => setPath(path.slice(0, i + 1))}>{name}</button>
                  </span>
                ))}
              </div>
              {folders.map(([name, count]) => (
                <button className="pm-folder" key={name} onClick={() => setPath([...path, name])}>
                  <Folder size={16} />
                  <span>{name}</span>
                  <small>{count}</small>
                  <ChevronRight size={14} />
                </button>
              ))}
            </>
          )}
          <div className="pm-label">
            {q
              ? '検索結果'
              : path.length
                ? 'この用途のステンシル'
                : tab === 'すべて'
                  ? 'すべてのステンシル'
                  : tab}{' '}
            {items.length}
          </div>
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
                  <small>{getUseCasePath(item).slice(-2).join(' / ')}</small>
                </span>
              </button>
              <Favorite item={item} catalog={catalog} />
            </div>
          ))}
          {!items.length && (
            <div className="pm-empty">
              <FolderOpen size={22} />
              {q
                ? '該当するステンシルがありません'
                : tab === 'お気に入り'
                  ? '星を押すとここに追加されます'
                  : tab === '最近使用'
                    ? '生成したステンシルがここに並びます'
                    : 'ステンシルがありません'}
            </div>
          )}
        </>
      )}
    </aside>
  );
}
