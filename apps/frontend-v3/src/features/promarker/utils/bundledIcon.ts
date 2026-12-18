// Icons are part of the revision's YAML. Never load URLs or render SVG from a stencil.
const prefix = 'data:image/png;base64,';
const size = 64;

function fitsPng(bytes: Uint8Array, limit: number) {
  if (
    bytes.length < 24 ||
    ![137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82].every((b, i) => bytes[i] === b)
  )
    return false;
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.length);
  return [view.getUint32(16), view.getUint32(20)].every((n) => n > 0 && n <= limit);
}

export function isBundledIcon(value: string) {
  if (!value.startsWith(prefix) || value.length > 32768) return false;
  const payload = value.slice(prefix.length);
  if (payload.length % 4 || !/^[A-Za-z0-9+/]+={0,2}$/.test(payload)) return false;
  return fitsPng(
    Uint8Array.from(atob(payload.slice(0, 32)), (c) => c.charCodeAt(0)),
    size,
  );
}

export async function bundleIcon(file: File) {
  if (file.size > 1024 * 1024 || !fitsPng(new Uint8Array(await file.slice(0, 24).arrayBuffer()), 2048))
    throw Error('1 MB 以下・縦横 2048 px 以下の PNG を選択してください。');
  const image = await createImageBitmap(file).catch(() => {
    throw Error('PNG を読み込めません。');
  });
  try {
    // Re-encode only the pixels, dropping metadata and any extra frames.
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = size;
    const ctx = canvas.getContext('2d');
    if (!ctx) throw Error('画像を変換できません。');
    const ratio = size / Math.max(image.width, image.height);
    const w = image.width * ratio,
      h = image.height * ratio;
    ctx.drawImage(image, (size - w) / 2, (size - h) / 2, w, h);
    const result = canvas.toDataURL('image/png');
    if (!isBundledIcon(result)) throw Error('アイコンを変換できません。');
    return result;
  } finally {
    image.close();
  }
}
