import { toast } from '@mirel/ui';
import { useMutation } from '@tanstack/react-query';
import { apiClient } from '@/lib/api/client';
import { toastMessages } from '../constants/toastMessages';
import { formatError } from '@/lib/utils/error';
import type { PreviewFile } from '../utils/preview';
import type { GenerateResult } from '../types/api';

export function useGenerate() {
  return useMutation({
    mutationFn: async (params: Record<string, unknown>) => {
      const { data } = await apiClient.post('/apps/mste/api/generate', { content: params });
      if (data.errors?.length) throw new Error(data.errors.join(', '));
      const result: GenerateResult = data.data;
      const file = Object.entries(result?.files?.[0] ?? {})[0];
      if (!file) throw new Error('生成ファイルがありません。');
      const [fileId, name] = file;
      const response = await apiClient.post<Blob>(
        '/commons/download',
        { content: [{ fileId }] },
        { responseType: 'blob' },
      );
      const blob = response.data;
      if (!blob.size || blob.type.includes('json')) throw new Error('生成ファイルを取得できませんでした。');
      const filename = name || 'promarker.zip';
      // Keep the original archive in memory so the explicit save matches the preview byte for byte.
      let files: PreviewFile[] = [];
      if (blob.size <= 16 * 1024 * 1024) {
        try {
          const { readPreview } = await import('../utils/preview');
          files = readPreview(new Uint8Array(await blob.arrayBuffer()));
        } catch {
          // Unsupported archive: still offer the original ZIP for manual download.
        }
      }
      return { blob, filename, files };
    },
    onError: (error) => toast({ ...toastMessages.generateError, description: formatError(error) }),
  });
}
