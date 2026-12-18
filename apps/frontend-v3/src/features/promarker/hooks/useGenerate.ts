import { toast } from '@mirel/ui';
import { useMutation } from '@tanstack/react-query';
import { apiClient } from '@/lib/api/client';
import { toastMessages } from '../constants/toastMessages';
import { formatError } from '@/lib/utils/error';
import type { GenerateResult } from '../types/api';

export function download(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 30000);
}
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
      return { blob, filename };
    },
    onError: (error) => toast({ ...toastMessages.generateError, description: formatError(error) }),
  });
}
