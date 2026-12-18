import { useState } from 'react';
import { browse } from '../utils/catalog';
import type { Catalog } from './useCatalog';

export function useExplorer(catalog: Catalog) {
  const [path, setPath] = useState<string[]>([]);
  const [q, search] = useState('');
  const [tab, choose] = useState('すべて');
  const source =
    tab === 'お気に入り'
      ? catalog.stencils.filter((x) => catalog.stars.includes(x.id))
      : tab === '最近使用'
        ? catalog.recent.flatMap((id) => catalog.stencils.filter((x) => x.id === id))
        : catalog.stencils;
  const { items, folders } = browse(source, path, q);
  return { path, setPath, q, search, tab, choose, items, folders };
}
