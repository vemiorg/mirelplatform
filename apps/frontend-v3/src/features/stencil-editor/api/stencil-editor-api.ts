/**
 * ステンシルエディタAPI
 */
import { useAuthStore } from '@/stores/authStore';
import { createWork } from './work';
import { apiClient } from '@/lib/api/client';
import type {
  LoadStencilResponse,
  SaveStencilRequest,
  SaveStencilResponse,
  VersionInfo,
  ListStencilsResponse,
} from '../types';

const API_BASE = '/apps/mste/editor';

/**
 * ステンシル情報を取得
 */
export const loadStencil = async (
  stencilId: string,
  serial: string
): Promise<LoadStencilResponse> => {
  // stencilIdは既に/で始まっている（例: /springboot/service）
  const url = `${API_BASE}${stencilId}/${serial}`;
  console.log('🌐 loadStencil API呼び出し:', {
    API_BASE,
    stencilId,
    serial,
    url,
  });
  
  const response = await apiClient.get(url);
  
  if (response.data.errors && response.data.errors.length > 0) {
    throw new Error(response.data.errors.join(', '));
  }

  return response.data.data;
};

/**
 * ステンシルを保存
 */
export const saveStencil = async (
  request: SaveStencilRequest
): Promise<SaveStencilResponse> => {
  const tenant = useAuthStore.getState().currentTenant?.tenantId;
  if (!tenant) throw new Error('テナントを選択してください。');
  const files = Object.fromEntries(request.files.map((file) => [file.path, file.content]));
  if (Object.keys(files).length !== request.files.length) throw new Error('ファイル名が重複しています。');
  const key = await createWork(tenant, request.stencilId, files, request.serial, request.createOnly);
  return { success: true, newSerial: key.serial };
};

/**
 * カテゴリ共通設定を保存
 */
export const saveCommonSettings = async (
  categoryId: string,
  content: string
): Promise<void> => {
  // categoryIdは既に/で始まっている可能性がある
  const normalizedCategoryId = categoryId.startsWith('/') ? categoryId.slice(1) : categoryId;
  const response = await apiClient.post(`${API_BASE}/common/${normalizedCategoryId}`, {
    content: { yamlContent: content },
  });

  if (response.data.errors && response.data.errors.length > 0) {
    throw new Error(response.data.errors.join(', '));
  }
};

/**
 * バージョン履歴を取得
 */
export const getVersionHistory = async (
  stencilId: string
): Promise<VersionInfo[]> => {
  // stencilIdは既に/で始まっている（例: /springboot/service）
  const response = await apiClient.get(`${API_BASE}${stencilId}/versions`);

  if (response.data.errors && response.data.errors.length > 0) {
    throw new Error(response.data.errors.join(', '));
  }

  return response.data.data;
};

/**
 * ステンシル一覧を取得
 */
export const listStencils = async (
  categoryId?: string
): Promise<ListStencilsResponse> => {
  const params = categoryId ? { categoryId } : {};
  const response = await apiClient.get(`${API_BASE}/list`, { params });

  if (response.data.errors && response.data.errors.length > 0) {
    throw new Error(response.data.errors.join(', '));
  }

  return response.data.data;
};
