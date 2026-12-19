import type { Page } from '@playwright/test';

// The default CI profile intentionally has no publisher accounts or isolated worker.
// Exercise the real editor, routing and private-save contract without enabling publication.
export async function workingCopy(page: Page) {
  let work:
    { key: { id: string; serial: string; version: string }; files: Record<string, string> } | undefined;
  await page.route('**/apps/mste/editor/list*', async (route) => {
    const response = await route.fetch();
    const json = await response.json();
    json.data.versions = { work: true, reviews: true, catalog: false };
    await route.fulfill({ response, json });
  });
  await page.route('**/apps/mste/authoring/reviews/**', async (route) => {
    const op = new URL(route.request().url()).pathname.split('/').pop();
    if (op === 'versions')
      return route.fulfill({
        json: {
          work: work ? [work.key] : [],
          live: [],
          entries: [],
          editable: true,
          destinations: [{ scope: 'team:test', workflow: null, publisher: false }],
        },
      });
    if (op === 'work' && work) return route.fulfill({ json: work });
    if (op === 'save') {
      const { key, files } = route.request().postDataJSON();
      if (key.version !== (work?.key.version ?? null)) return route.fulfill({ status: 409 });
      work = { key: { ...key, version: crypto.randomUUID() }, files };
      return route.fulfill({ json: work.key });
    }
    return route.fulfill({ status: 403 });
  });
  return () => work!;
}
