import { useCallback, useState, useEffect } from 'react';
import { listStencils } from '@/features/stencil-editor/api/stencil-editor-api';
import type { ListStencilsResponse } from '@/features/stencil-editor/types';
import { useAuthStore } from '@/stores/authStore';
import { preferenceKey } from '../utils/catalog';

type Prefs = { stars: string[]; recent: string[] };
function read(key: string): Prefs {
  try {
    const v = JSON.parse(localStorage.getItem(key) ?? 'null');
    if ([v?.stars, v?.recent].every((a) => Array.isArray(a) && a.every((x) => typeof x === 'string')))
      return v;
  } catch {
    /* Storage may be disabled. */
  }
  return { stars: [], recent: [] };
}
export function useCatalog() {
  const key = useAuthStore((state) =>
    preferenceKey(state.currentTenant?.tenantId ?? '', state.user?.userId ?? ''),
  );
  const [stored, setStored] = useState(() => ({ key, ...read(key) }));
  const prefs = stored.key === key ? stored : read(key);
  const update = (kind: keyof Prefs, id: string) => {
    const arr = prefs[kind];
    const list = arr.filter((x) => x !== id);
    if (kind === 'recent' || !arr.includes(id)) list.unshift(id);
    const next = { ...prefs, key, [kind]: kind === 'recent' ? list.slice(0, 20) : list };
    setStored(next);
    try {
      localStorage.setItem(key, JSON.stringify(next));
    } catch {
      /* keep in session */
    }
  };
  const [version, bump] = useState(0);
  const [data, set] = useState<ListStencilsResponse>({ categories: [], stencils: [] });
  const [status, statusTo] = useState<'loading' | 'failed' | 'ready'>('loading');
  const refresh = useCallback(() => {
    statusTo('loading');
    bump((x) => x + 1);
  }, []);
  useEffect(() => {
    let active = true;
    listStencils()
      .then((r) => {
        if (active) {
          set(r);
          statusTo('ready');
        }
      })
      .catch(() => {
        if (active) statusTo('failed');
      });
    return () => {
      active = false;
    };
  }, [version, key]);
  return { ...data, ...prefs, status, refresh, update };
}
export type Catalog = ReturnType<typeof useCatalog>;
