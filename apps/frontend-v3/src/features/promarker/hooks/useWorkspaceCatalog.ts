import { useEffect, useState } from 'react';
import { catalogCall } from '@/features/stencil-editor/api/draftReviews';
import type { StencilListItem } from '@/features/stencil-editor/types';
import { useCatalog } from './useCatalog';

type Row = { id: string; serial: string; name?: string; tags?: string[]; useCase?: string };
export function publishedItem(row: Row): StencilListItem {
  // The same id and serial may exist in the legacy master with different source bytes.
  return {
    id: 'published:' + row.id + '@' + row.serial,
    published: { id: row.id, serial: row.serial },
    name: row.name || row.id,
    useCase: row.useCase,
    latestSerial: row.serial,
    versionCount: 1,
    categoryId: '',
    categoryName: '公開版',
    description: '',
    lastUpdate: '',
    lastUpdateUser: '',
    tags: row.tags ?? [],
  };
}

export function useWorkspaceCatalog(tenant: string | undefined, only: boolean) {
  const local = useCatalog();
  const enabled = local.versions?.catalog === true;
  const [index, set] = useState<{ rows: StencilListItem[]; failed: boolean }>();
  useEffect(() => {
    if (!tenant || !enabled || local.status !== 'ready') return;
    let active = true;
    const timer = setTimeout(() => {
      catalogCall<{ stencils: Row[] }>(tenant, 'index', {})
        .then((result) => {
          if (active) set({ rows: result.stencils.map(publishedItem), failed: false });
        })
        .catch(() => {
          if (active) set({ rows: [], failed: true });
        });
    }, 0);
    return () => {
      active = false;
      clearTimeout(timer);
    };
  }, [tenant, enabled, local.status]);
  const rows = enabled && tenant ? (index?.rows ?? []) : [];
  return {
    ...local,
    stencils: only ? rows : [...rows, ...local.stencils],
    status: enabled && tenant && !index && local.status === 'ready' ? ('loading' as const) : local.status,
    indexFailed: !!index?.failed || (only && local.status === 'ready' && !enabled),
    refresh: () => {
      set(undefined);
      local.refresh();
    },
  };
}
