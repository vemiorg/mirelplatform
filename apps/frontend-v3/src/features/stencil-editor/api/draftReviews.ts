import { useAuthStore } from '@/stores/authStore';

export interface Target {
  scope: string;
  id: string;
  serial: string;
}

export interface Entry {
  target: Target;
  pin: string;
  active: string | null;
  event: string;
  source: string;
  author: string;
  submitted: string;
  request: string;
  output: string;
  approved: boolean;
  published: boolean;
  canApprove: boolean;
  canPublish: boolean;
}

export interface Detail {
  entry: Entry;
  current: Record<string, string>;
  draft: Record<string, string>;
  history: {
    operation: string;
    serial: string;
    actor: string;
    evidence: string;
    at: string;
  }[];
}

const errors: Record<number, string> = {
  400: '入力内容を確認してください。',
  401: 'ログインし直してください。',
  403: '担当権限または確認コードを確認してください。',
  404: 'この環境では下書きレビューが無効です。',
  409: 'レビュー内容が変わりました。一覧を更新して差分を再確認してください。',
  429: '確認コードの再送は1分後にお試しください。',
};

// Keep source text and confirmation codes out of the generic API client's debug logs.
export async function review<T>(tenant: string, path: string, body?: unknown): Promise<T> {
  const session = useAuthStore.getState();
  if (tenant !== session.currentTenant?.tenantId || !session.user?.roles?.includes('ADMIN'))
    throw new Error(errors[403]);
  // A new tab can restore the profile via HttpOnly cookies without a bearer token.
  if (!session.tokens?.accessToken && !(await session.refreshAccessToken())) throw new Error(errors[401]);
  const { tokens, currentTenant, user } = useAuthStore.getState();
  if (!tokens?.accessToken) throw new Error(errors[401]);
  if (tenant !== currentTenant?.tenantId || user?.userId !== session.user.userId || !user?.roles?.includes('ADMIN'))
    throw new Error(errors[403]);
  const response = await fetch('/mapi/apps/mste/authoring/reviews' + path, {
    method: body ? 'POST' : 'GET',
    cache: 'no-store',
    redirect: 'error',
    headers: {
      Authorization: 'Bearer ' + tokens.accessToken,
      'X-Tenant-ID': tenant,
      'Content-Type': 'application/json',
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  if (!response.ok)
    throw new Error(errors[response.status] ?? '通信に失敗しました。一覧で最新の状態を確認してください。');
  return response.json();
}
