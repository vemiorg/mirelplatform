import { useState } from 'react';
import { tagOptions, withTags } from '../utils/tags';
import { browse, browseLevel } from '../utils/catalog';
import type { Catalog } from './useCatalog';

export const views = ['用途別', '一覧', 'お気に入り', '最近使用'] as const;
type View = (typeof views)[number];

export function useExplorer(catalog: Catalog, flat = false) {
  const [path, setPath] = useState<string[]>([]);
  const [tags, setTags] = useState<string[]>([]);
  const [q, search] = useState('');
  const [tab, choose] = useState<View>(flat ? '一覧' : '用途別');
  const source =
    tab === 'お気に入り'
      ? catalog.stencils.filter((x) => catalog.stars.includes(x.id))
      : tab === '最近使用'
        ? catalog.recent.flatMap((id) => catalog.stencils.filter((x) => x.id === id))
        : catalog.stencils;
  const scope = tab === '用途別' ? path : null;
  const filtered = withTags(source, tags);
  const results = browseLevel(filtered, scope, q, tags.length > 0);
  const matches = browse(filtered, scope ?? [], q).items;
  const options = tagOptions(matches);
  return { count: matches.length, tags, setTags, options, path, setPath, q, search, tab, choose, ...results };
}
