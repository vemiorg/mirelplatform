export const toastMessages = {
  generateError: {
    title: '生成に失敗しました',
    description: '入力内容を確認し、再度お試しください。',
    variant: 'destructive' as const,
  },
  clearAll: {
    title: '入力をリセットしました',
    variant: 'info' as const,
  },
  clearStencil: {
    title: 'ステンシル情報を再取得しました',
    variant: 'info' as const,
  },
  reloadSuccess: {
    title: 'マスタをリロードしました',
    variant: 'success' as const,
  },
  reloadError: {
    title: 'リロードに失敗しました',
    description: 'ネットワークまたは権限を確認してください。',
    variant: 'destructive' as const,
  },
  jsonApplySuccess: {
    title: 'JSONを適用しました',
    variant: 'success' as const,
  },
  jsonApplyError: {
    title: 'JSON適用時にエラーが発生しました',
    description: 'フォーマットを確認してください。',
    variant: 'destructive' as const,
  },
  fileUploadSuccess: {
    title: 'ファイルをアップロードしました',
    variant: 'success' as const,
  },
  fileUploadError: {
    title: 'ファイルアップロードに失敗しました',
    description: 'ネットワーク状態を確認して再度お試しください。',
    variant: 'destructive' as const,
  },
} as const

export type ToastMessageKey = keyof typeof toastMessages
