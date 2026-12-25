import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { MiraAdminPage } from '../MiraAdminPage';
import { miraAdminApi } from '@/lib/api/mira-admin';

vi.mock('@/lib/api/mira', () => ({
  getProviders: vi.fn().mockResolvedValue([]),
  getModels: vi.fn().mockResolvedValue([]),
}));

vi.mock('recharts', () => ({
  ResponsiveContainer: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
  BarChart: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
  Bar: () => null,
  XAxis: () => null,
  YAxis: () => null,
  CartesianGrid: () => null,
  Tooltip: () => null,
  Legend: () => null,
}));

describe('MiraAdminPage Insights CSV export', () => {
  beforeEach(() => {
    vi.spyOn(miraAdminApi, 'getAiConfig').mockResolvedValue({});
    vi.spyOn(miraAdminApi, 'getLimitsConfig').mockResolvedValue({});
    vi.spyOn(miraAdminApi, 'getSystemContexts').mockResolvedValue([]);
    vi.spyOn(miraAdminApi, 'getTokenUsage').mockResolvedValue({
      tenantId: 'default',
      date: '2026-12-25',
      totalTokens: 1234,
    });
    vi.spyOn(miraAdminApi, 'getTokenUsageTrend').mockResolvedValue([]);
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('opens the /mapi-prefixed conversation CSV export endpoint for the selected tenant', async () => {
    const user = userEvent.setup();
    const openSpy = vi.spyOn(window, 'open').mockImplementation(() => null);

    render(
      <MemoryRouter>
        <MiraAdminPage />
      </MemoryRouter>
    );

    const insightsTab = screen.getByRole('tab', { name: /インサイト/i });
    await user.click(insightsTab);

    const csvButton = await screen.findByRole('button', { name: /CSV/i });
    await waitFor(() => {
      expect(miraAdminApi.getTokenUsage).toHaveBeenCalledWith('default');
    });

    await user.click(csvButton);

    expect(openSpy).toHaveBeenCalledTimes(1);
    expect(openSpy).toHaveBeenCalledWith(
      '/mapi/apps/mira/api/admin/conversations/export?tenantId=default',
      '_blank',
      'noopener,noreferrer'
    );
  });

  it('builds a /mapi-prefixed export URL with encoded tenantId', () => {
    expect(miraAdminApi.getConversationExportUrl('tenant/a&b=1')).toBe(
      '/mapi/apps/mira/api/admin/conversations/export?tenantId=tenant%2Fa%26b%3D1'
    );
  });
});
