import { apiClient } from '@/lib/api/client';
import type { ApiResponse } from '@/lib/api/types';
import type { SchDicModel, SchemaApiResponse } from '../types/modeler';

const BASE_URL = '/mapi/api/studio/modeler';
const MODELS_PATH = '/api/studio/models';

type ModelField = Omit<SchDicModel, 'modelId' | 'fieldId' | 'modelType'> & {
  pk: { modelId: string; fieldId: string };
};

interface ModelHeader {
  modelName: string;
  modelType: string;
  isHidden: boolean | null;
}

function toModelField({ fieldId, ...field }: SchDicModel) {
  return {
    pk: { fieldId },
    ...field,
    modelId: undefined,
    modelType: undefined,
    tenantId: undefined,
    version: undefined,
    createdAt: undefined,
    createdBy: undefined,
    updatedAt: undefined,
    updatedBy: undefined,
  };
}

function checkModelWrite(response: ApiResponse<unknown>) {
  if (response.errors?.length) throw new Error(response.errors.join(', '));
}

async function request(path: string, content: Record<string, any>): Promise<SchemaApiResponse> {
  const response = await fetch(`${BASE_URL}/${path}`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
    },
    body: JSON.stringify({ content }),
  });

  if (!response.ok) {
    throw new Error(`API Error: ${response.status} ${response.statusText}`);
  }

  return response.json();
}

export const modelerApi = {
  list: async (modelId: string, page: number = 1, size: number = 20, query: string = '') => {
      // Use DataController (REST)
      // GET /api/studio/data/{modelId}?page=...
      const params = new URLSearchParams({ page: page.toString(), size: size.toString(), q: query });
      const response = await fetch(`/mapi/api/studio/data/${modelId}?${params}`);
      if (!response.ok) throw new Error('Data API Error');
      const data = await response.json();
      return { data }; // Wrap to match expected SchemaApiResponse structure if needed, or update callers
  },
  load: (recordId: string) => request('load', { recordId }), // Legacy or DataController? DataController has get(recordId)
  save: (modelId: string, recordId: string | null, record: Record<string, any>) =>
    request('save', { modelId, recordId, record }), // DataController has POST/PUT
  deleteRecord: (recordId: string) => request('deleteRecord', { recordId }), // DataController has DELETE

  // Model Operations (REST)
  listModels: async () => {
    const response = await fetch('/mapi/api/studio/models');
    if (!response.ok) throw new Error('Failed to list models');
    const result = await response.json(); // ApiResponse<List<StuModelHeader>>
    // Transform to expected format { models: { value, text }[] }
    const models = (result.data || []).map((h: any) => ({
      value: h.modelId,
      text: h.modelName
    }));
    return { data: { models } };
  },

  listModel: async (modelId: string) => {
    const response = await fetch(`/mapi${MODELS_PATH}/${encodeURIComponent(modelId)}`);
    if (!response.ok) throw new Error('Failed to get model');
    const result: ApiResponse<{ header: ModelHeader | null; fields: ModelField[] }> = await response.json();
    if (!result.data?.header) throw new Error('Model not found');
    const { header, fields } = result.data;
    const modelers = fields.map(({ pk, ...field }) => ({ ...field, ...pk }));
    return { data: { header, modelers } };
  },

  createModel: async (modelId: string, modelName: string, isHidden: boolean, modelType: 'transaction' | 'master', fields: SchDicModel[]) => {
    const response = await apiClient.post<ApiResponse<ModelHeader>>(MODELS_PATH, {
      modelId, modelName, isHidden, modelType, fields: fields.map(toModelField),
    });
    checkModelWrite(response.data);
  },

  updateModel: async (modelId: string, modelName: string, isHidden: boolean, fields: SchDicModel[]) => {
    const path = `${MODELS_PATH}/${encodeURIComponent(modelId)}`;
    const header = await apiClient.put<ApiResponse<ModelHeader>>(path, { modelName, isHidden });
    checkModelWrite(header.data);
    const draft = await apiClient.put<ApiResponse<null>>(`${path}/draft`, {
      headerName: modelName, fields: fields.map(toModelField),
    });
    checkModelWrite(draft.data);
  },

  deleteModel: async (modelId: string) => {
      await fetch(`/mapi/api/studio/models/${modelId}`, { method: 'DELETE' });
      return { data: { deleted: true } };
  },

  // Code Operations (Legacy RPC)
  listCodeGroups: () => request('listCodeGroups', {}),
  listCode: (groupId: string) => request('listCode', { id: groupId }),
  saveCode: (groupId: string, details: any[]) => request('saveCode', { groupId, details }),
  deleteCode: (codeGroupId: string) => request('deleteCode', { codeGroupId }),
};
