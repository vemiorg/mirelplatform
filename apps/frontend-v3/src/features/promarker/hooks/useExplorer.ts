import { useState } from 'react';
import { browseLevel } from '../utils/catalog';
import type { Catalog } from './useCatalog';

export const views = ['用途別', '一覧', 'お気に入り', '最近使用'] as const;
type View = (typeof views)[number];

export function useExplorer(catalog: Catalog) {
  const [path, setPath] = useState<string[]>([]);
  const [q, search] = useState('');
  const [tab, choose] = useState<View>('用途別');
  const source =
    tab === 'お気に入り'
      ? catalog.stencils.filter((x) => catalog.stars.includes(x.id))
      : tab === '最近使用'
        ? catalog.recent.flatMap((id) => catalog.stencils.filter((x) => x.id === id))
        : catalog.stencils;
  const results = browseLevel(source, tab === '用途別' ? path : null, q);
  return { path, setPath, q, search, tab, choose, ...results };
}
