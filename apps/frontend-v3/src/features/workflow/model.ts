import { useAuthStore } from '@/stores/authStore';
export type Assignment = {
  org: string;
  name: string;
  primary: boolean;
  title: string;
};
export type Person = {
  id: string;
  name: string;
  role: string;
  memberships: Assignment[];
};
export const kinds = {
  SELF: '自己確認',
  CONFIRM: '関係者確認',
  NOTICE: '回覧',
  APPROVE: '承認',
};
export const sources = {
  APPLICANT: '申請者本人',
  OWNER: '対象の作成者',
  GROUP: 'グループ',
  ROLE: 'テナントの役割',
  PRIMARY: '申請者の主所属',
  CURRENT: '申請時の所属',
  ORGANIZATION: '指定組織',
  PERSON: '個人',
};
export const conditions = {
  ALWAYS: '必須',
  HIGH: '影響が大きい場合に必須',
  OPTIONAL: '任意',
};
export type Step = {
  kind: keyof typeof kinds;
  source: keyof typeof sources;
  name: string;
  ref: string;
  title: string;
  all: boolean;
  highOnly: boolean;
};
export type Flow = {
  name: string;
  operation: string;
  steps: Step[];
  fields: { key: string; label: string; required: keyof typeof conditions }[];
  selfApproval: boolean;
  checkOn: boolean;
  checkLabel: string;
  reauth: boolean;
};
export type Definition = {
  id: string;
  version: number;
  flow: Flow;
  edited: string;
  editor: string;
};
export type Design = {
  id: string;
  revision: number;
  value: { live?: Definition; draft?: Flow; editor: string; edited: string };
};
export type Home = {
  me: { id: string; tenant: string; manager: boolean };
  directory: {
    people: Record<string, Person>;
    groups: Record<string, { name: string; members: string[] }>;
  };
  designs: Design[];
  forms: Definition[];
  presets: Record<string, { name: string; steps: Step[] }>;
  operations: string[];
  cases: {
    id: string;
    title: string;
    target: string;
    operation?: string;
    resource?: ResourceRef;
    applicant: string;
    next: string;
    status: string;
    inbox: boolean;
    modified: string;
  }[];
};
export type Choice = {
  index: number;
  people: string[];
  excluded: Record<string, string>;
  skipped: boolean;
  basis: string;
};
export type Preview = {
  route: Choice[];
  warnings: {
    applicant: string;
    current: string;
    high: boolean;
    step: number;
    reason: string;
  }[];
};
export type ResourceRef = {
  scope: string;
  id: string;
  serial: string;
  pin: string;
  active: string | null;
  event: string;
};
export type Submission = {
  flowId: string;
  version: number;
  title: string;
  current: string;
  high: boolean;
  answers: Record<string, string>;
  resource?: ResourceRef | null;
};
export type View = {
  revision: number;
  assigned: boolean;
  next: string;
  data: {
    id: string;
    applicant: string;
    definition: Definition;
    status: string;
    step: number;
    answered: string[];
    job: string;
    result?: string;
    executionId?: string;
    attempts: number;
    notices: { round: number; step: number; user: string; read: boolean }[];
    revisions: {
      round: number;
      input: Submission;
      route: Choice[];
      target: { label: string };
    }[];
    history: {
      at: string;
      actor: string;
      message: string;
      step: number;
      round: number;
      comment: string;
      check?: string;
      requestId: string;
      next: string;
      target: string;
    }[];
  };
};
export const uid = () => crypto.randomUUID();
export const date = (at: string) =>
  new Date(at).toLocaleString('ja-JP', {
    dateStyle: 'short',
    timeStyle: 'medium',
  });
export const person = (h: Home, id: string) => h.directory.people[id]?.name || id;
export const operation = (op: string) =>
  op === 'promarker.publish' ? 'ProMarker ・ ステンシル公開' : op || '単独申請';
export const step = (kind: Step['kind'] = 'APPROVE'): Step => ({
  kind,
  name: kinds[kind],
  source: kind === 'SELF' ? 'APPLICANT' : 'ROLE',
  ref: kind === 'SELF' ? '' : 'OWNER',
  title: '',
  all: false,
  highOnly: false,
});
export const fresh = (): Flow => ({
  name: '',
  operation: '',
  steps: [step()],
  fields: [],
  selfApproval: false,
  checkOn: false,
  checkLabel: '',
  reauth: false,
});
export type Run = (fn: () => Promise<void>, label?: string) => void;
export class Rejected extends Error {}
export async function api<T>(
  tenant: string,
  path = '',
  body?: unknown,
  method = body ? 'POST' : 'GET',
): Promise<T> {
  const session = useAuthStore.getState();
  const same = () =>
    useAuthStore.getState().currentTenant?.tenantId === tenant &&
    useAuthStore.getState().user?.userId === session.user?.userId;
  if (!session.user || !same()) throw new Rejected('テナントを確認してください');
  if (!session.tokens?.accessToken && !(await session.refreshAccessToken()))
    throw new Rejected('ログインし直してください');
  const token = useAuthStore.getState().tokens?.accessToken;
  if (!same() || !token) throw new Rejected('ログイン状態を確認してください');
  const res = await fetch('/mapi/workflow' + path, {
    method,
    cache: 'no-store',
    redirect: 'error',
    signal: AbortSignal.timeout(30000),
    headers: {
      Authorization: 'Bearer ' + token,
      'X-Tenant-ID': tenant,
      'Content-Type': 'application/json',
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  if (!same()) throw new Error();
  const raw = await res.text();
  if (res.status >= 500 || res.status === 408) throw new Error();
  if (!res.ok) {
    let msg;
    try {
      msg = JSON.parse(raw).message;
    } catch {
      /* HTTP error without JSON */
    }
    throw new Rejected(msg || '操作を受け付けられませんでした。権限と入力を確認してください');
  }
  return (raw ? JSON.parse(raw) : undefined) as T;
}
