export const workflowSections = [
  {
    path: '/workflow',
    title: '業務ワークフロー',
    description: '承認フローや業務プロセスの定義・実行をまとめて管理する機能です。',
  },
  {
    path: '/workflow/process',
    title: 'プロセス定義',
    description: '承認や作業のステップを組み合わせて、業務プロセスを定義できるようになります。',
  },
  {
    path: '/workflow/tasks',
    title: '実行 / タスク一覧',
    description: '実行中のプロセスや、担当するタスクの進捗を確認できるようになります。',
  },
  {
    path: '/workflow/audit',
    title: '監査ログ',
    description: 'プロセスの実行履歴やタスクへの操作を確認できるようになります。',
  },
] as const

export type WorkflowSection = (typeof workflowSections)[number]
