import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AttachmentPreview } from './AttachmentPreview';

const remoteFile = { id: 'attachment', fileId: 'file-123', name: 'attachment.txt', size: 20 };
const fileUrl = '/mapi/apps/mira/api/files/file-123';

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe('AttachmentPreview', () => {
  it.each(['text', 'code'] as const)('loads remote %s content through the API', async (type) => {
    const fetchFile = vi.fn(async (url: string) =>
      url === fileUrl
        ? new Response('Remote attachment content')
        : new Response(null, { status: 404 }),
    );
    vi.stubGlobal('fetch', fetchFile);
    render(<AttachmentPreview item={{ ...remoteFile, type }} readonly />);

    await act(async () => {
      fireEvent.click(screen.getByText(remoteFile.name));
    });
    expect(fetchFile).toHaveBeenCalledWith(fileUrl);
    expect(await screen.findByText('Remote attachment content')).toBeInTheDocument();
  });

  it('shows an error when the remote preview request fails', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(null, { status: 404 })));
    render(<AttachmentPreview item={{ ...remoteFile, type: 'text' }} readonly />);

    fireEvent.click(screen.getByText(remoteFile.name));
    expect(await screen.findByText('プレビューを取得できませんでした。')).toBeInTheDocument();
  });

  it('downloads a remote file from the preview dialog through the API', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('Remote attachment content')));
    const download = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    render(<AttachmentPreview item={{ ...remoteFile, type: 'text' }} readonly />);

    fireEvent.click(screen.getByText(remoteFile.name));
    await screen.findByText('Remote attachment content');
    fireEvent.click(screen.getByRole('button', { name: 'ダウンロード' }));

    expect(download).toHaveBeenCalledOnce();
    expect(download.mock.contexts[0]).toHaveAttribute('href', fileUrl);
    expect(download.mock.contexts[0]).toHaveAttribute('download', remoteFile.name);
  });

  it.each(['document', 'other'] as const)('links directly to a remote %s download through the API', (type) => {
    render(<AttachmentPreview item={{ ...remoteFile, type }} readonly />);

    const download = screen.getByRole('link', { name: 'ダウンロード' });
    expect(download).toHaveAttribute('href', fileUrl);
    expect(download).toHaveAttribute('download', remoteFile.name);
  });

  it('previews a local text attachment without requesting a remote file', async () => {
    const fetchFile = vi.fn();
    vi.stubGlobal('fetch', fetchFile);
    const file = new File(['Local attachment content'], 'local.txt', { type: 'text/plain' });
    render(<AttachmentPreview item={{ id: 'local', file, name: file.name, size: file.size, type: 'text' }} />);

    fireEvent.click(screen.getByText(file.name));
    expect(await screen.findByText('Local attachment content')).toBeInTheDocument();
    expect(fetchFile).not.toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: 'ダウンロード' })).not.toBeInTheDocument();
  });

  it('uses the supplied URL for a remote image preview and download', () => {
    const previewUrl = '/mapi/apps/mira/api/files/image-123';
    const image = { ...remoteFile, fileId: 'image-123', name: 'image.png', type: 'image' as const, previewUrl };
    const download = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    render(<AttachmentPreview item={image} readonly />);

    expect(screen.getByRole('img', { name: image.name })).toHaveAttribute('src', previewUrl);
    fireEvent.click(screen.getByRole('button', { name: image.name }));
    const dialog = within(screen.getByRole('dialog'));
    expect(dialog.getByRole('img', { name: image.name })).toHaveAttribute('src', previewUrl);

    fireEvent.click(dialog.getByRole('button', { name: 'ダウンロード' }));
    expect(download).toHaveBeenCalledOnce();
    expect(download.mock.contexts[0]).toHaveAttribute('href', previewUrl);
  });
});
