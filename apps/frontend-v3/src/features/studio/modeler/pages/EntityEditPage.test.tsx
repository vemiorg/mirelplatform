import type { ReactNode } from 'react';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { apiClient } from '@/lib/api/client';
import { EntityEditPage } from './EntityEditPage';

const toast = vi.fn();
const fetchModel = vi.fn<typeof fetch>();

vi.mock('@mirel/ui', async (importOriginal) => ({
  ...await importOriginal<typeof import('@mirel/ui')>(),
  useToast: () => ({ toast }),
}));
vi.mock('../../layouts', () => ({
  StudioLayout: ({ children }: { children: ReactNode }) => children,
}));
vi.mock('../../components/StudioNavigation', () => ({ StudioNavigation: () => null }));
vi.mock('../components/ModelerTree', () => ({ ModelerTree: () => null }));
vi.mock('../components/layout/ModelerPropertyPanel', () => ({ ModelerPropertyPanel: () => null }));

const modelsPath = '/mapi/api/studio/models';
const modelId = 'customer_order';
const renderEditor = (id = 'new') => render(
  <MemoryRouter initialEntries={[`/apps/studio/modeler/entities/${id}`]}>
    <Routes>
      <Route path="/apps/studio/modeler/entities/:entityId" element={<EntityEditPage />} />
      <Route path="/apps/studio/modeler/entities" element={<h1>エンティティ一覧</h1>} />
    </Routes>
  </MemoryRouter>,
);

async function fillNewEntity() {
  const user = userEvent.setup();
  renderEditor();
  await user.type(screen.getByPlaceholderText('e.g. customer_order'), modelId);
  await user.type(screen.getByPlaceholderText('e.g. Customer Order'), 'Customer Order');
  return user;
}

function mockModelRequests(reject: (method: string, path: string) => boolean) {
  const requests: { method: string; path: string; body: unknown }[] = [];
  fetchModel.mockImplementation(async (input, init) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    const request = input instanceof Request ? input : undefined;
    const method = request?.method ?? init?.method ?? 'GET';
    const path = new URL(url, window.location.origin).pathname;
    const body = request ? await request.text() : init?.body;
    requests.push({ method, path, body: typeof body === 'string' && body ? JSON.parse(body) : undefined });
    const failed = reject(method, path);
    return Response.json(
      {
        data: { modelId, header: { modelName: 'Customer Order', modelType: 'master', isHidden: false }, fields: [] },
        errors: failed ? ['Save failed'] : [],
      },
      { status: failed ? 500 : 200 },
    );
  });
  return requests;
}

describe('EntityEditPage save', () => {
  const { adapter, baseURL, env } = apiClient.defaults;

  beforeEach(() => {
    toast.mockClear();
    fetchModel.mockReset();
    vi.stubGlobal('fetch', fetchModel);
    apiClient.defaults.adapter = 'fetch';
    apiClient.defaults.baseURL = new URL(baseURL!, window.location.origin).href;
    apiClient.defaults.env = { ...env, fetch: fetchModel };
  });

  afterEach(() => {
    apiClient.defaults.adapter = adapter;
    apiClient.defaults.baseURL = baseURL;
    apiClient.defaults.env = env;
    vi.unstubAllGlobals();
  });

  it('creates the model with its fields before reporting success and returning to the list', async () => {
    let created = false;
    const requests = mockModelRequests((method, path) => {
      if (method === 'POST' && path === modelsPath) created = true;
      return !created;
    });
    const user = await fillNewEntity();
    await user.click(screen.getByRole('radio', { name: 'トランザクション' }));
    await user.click(screen.getByRole('checkbox', { name: '隠しモデル' }));
    await user.click(screen.getByRole('button', { name: '+ フィールド追加' }));
    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(toast).toHaveBeenCalledWith(expect.objectContaining({ variant: 'success' })));
    expect(requests).toEqual([{
      method: 'POST',
      path: modelsPath,
      body: {
        modelId,
        modelName: 'Customer Order',
        modelType: 'transaction',
        isHidden: true,
        fields: [{ pk: { fieldId: 'field_1' }, fieldName: 'Field 1', widgetType: 'text' }],
      },
    }]);
    expect(await screen.findByRole('heading', { name: 'エンティティ一覧' })).toBeVisible();
  });

  it('reports an error rather than success when the server rejects creation', async () => {
    const requests = mockModelRequests(() => true);
    const user = await fillNewEntity();
    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(toast).toHaveBeenCalled());
    expect(toast).toHaveBeenCalledWith(expect.objectContaining({ variant: 'destructive' }));
    expect(toast).not.toHaveBeenCalledWith(expect.objectContaining({ variant: 'success' }));
    expect(requests).toHaveLength(1);
    expect(screen.getByPlaceholderText('e.g. customer_order')).toHaveValue(modelId);
  });

  it.each(['', '/draft'])('reports an error when updating an existing model%s fails', async (suffix) => {
    const requests = mockModelRequests((method, path) => method === 'PUT' && path === `${modelsPath}/${modelId}${suffix}`);
    const user = userEvent.setup();
    renderEditor(modelId);
    await screen.findByDisplayValue('Customer Order');
    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(toast).toHaveBeenCalled());
    expect(toast).toHaveBeenCalledWith(expect.objectContaining({ variant: 'destructive' }));
    expect(toast).not.toHaveBeenCalledWith(expect.objectContaining({ variant: 'success' }));
    expect(requests.map(({ method, path }) => [method, path])).toEqual([
      ['GET', `${modelsPath}/${modelId}`],
      ['PUT', `${modelsPath}/${modelId}`],
      ...(suffix ? [['PUT', `${modelsPath}/${modelId}/draft`]] : []),
    ]);
  });
});
