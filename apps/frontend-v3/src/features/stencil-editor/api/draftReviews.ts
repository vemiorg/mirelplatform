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
  403: '担当権限とテナントを確認してください。',
  404: '版管理を利用できません。管理者に設定を確認してください。',
  409: '作業版または公開状況が変わりました。版管理で最新の版と差分を再確認してください。',
  422: '定義・版番号・入力値を確認してテスト生成をやり直してください。',
  429: 'しばらく待ってから再試行してください。',
};

// Keep source text and confirmation codes out of the generic API client's debug logs.
export async function review<T>(tenant: string, path: string, body?: unknown): Promise<T> {
  return request<T>(tenant, '/authoring/reviews' + path, body, true);
}

export function catalogCall<T>(tenant: string, op: string, body: unknown) {
  return request<T>(tenant, '/catalog/' + op, body, false);
}

async function request<T>(tenant: string, path: string, body: unknown, admin: boolean): Promise<T> {
  const session = useAuthStore.getState();
  if (
    tenant !== session.currentTenant?.tenantId ||
    !session.user ||
    (admin && !session.user.roles?.includes('ADMIN'))
  )
    throw new Error(errors[403]);
  // A new tab can restore the profile via HttpOnly cookies without a bearer token.
  if (!session.tokens?.accessToken && !(await session.refreshAccessToken())) throw new Error(errors[401]);
  const { tokens, currentTenant, user } = useAuthStore.getState();
  if (!tokens?.accessToken) throw new Error(errors[401]);
  if (
    tenant !== currentTenant?.tenantId ||
    user?.userId !== session.user.userId ||
    (admin && !user?.roles?.includes('ADMIN'))
  )
    throw new Error(errors[403]);
  const response = await fetch('/mapi/apps/mste' + path, {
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
  const after = useAuthStore.getState();
  if (after.currentTenant?.tenantId !== tenant || after.user?.userId !== session.user.userId)
    throw new Error(errors[403]);
  if (response.status === 409 && (path.endsWith('/confirm') || path.endsWith('/save'))) {
    const reason = (await response.json().catch(() => null))?.reason;
    if (reason === 'header_mismatch') throw new Error('設定ファイルの ID と版番号を確認してください。');
    if (reason === 'id_in_use')
      throw new Error('同じ ID のステンシルがあります。別の ID を指定してください。');
    if (reason === 'serial_in_use')
      throw new Error('確定済みの版番号です。編集で別の版番号を指定して保存してください。');
    if (reason === 'output_changed')
      throw new Error(
        '再検証で生成結果が変わりました。日時などの変動する値を入力項目に移し、テスト生成し直してください。',
      );
  }
  if (response.status === 403 && path.endsWith('/publish'))
    throw new Error('公開できません。一覧を更新し、公開先の設定と担当権限を確認してください。');
  if (!admin && !response.ok && response.status !== 429)
    throw new Error(
      response.status === 422
        ? '入力値と項目の型を確認してください。'
        : '公開カタログを取得できません。公開版と利用権限を確認してください。',
    );
  if (!response.ok)
    throw new Error(errors[response.status] ?? '通信に失敗しました。一覧で最新の状態を確認してください。');
  return response.json();
}
