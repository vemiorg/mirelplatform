import { parseDocument } from 'yaml';
import type { StencilConfig, StencilFile, SaveStencilRequest } from '../types';

const starter: StencilFile[] = [
  {
    name: 'stencil-settings.yml',
    path: 'stencil-settings.yml',
    isEditable: true,
    type: 'stencil-settings',
    content: `stencil:
  config: {}
  dataElement:
    - id: message
  dataDomain:
    - id: message
      name: メッセージ
      type: text
      value: Hello
      validation:
        required: true
`,
  },
  {
    name: 'message.txt.ftl',
    path: 'files/message.txt.ftl',
    isEditable: true,
    type: 'template',
    content: '${message}\n',
  },
];

export function makeRequest(
  config: StencilConfig,
  source?: StencilFile[],
  createOnly = !source,
): SaveStencilRequest {
  const files = (source ?? starter).map((file) => {
    if (file.path !== 'stencil-settings.yml') return file;
    const doc = parseDocument(file.content);
    if (doc.errors.length) throw doc.errors[0];
    for (const key of [
      'id',
      'categoryId',
      'categoryName',
      'name',
      'description',
      'useCase',
      'icon',
      'lastUpdate',
      'lastUpdateUser',
      'serial',
    ] as const) {
      doc.setIn(['stencil', 'config', key], config[key] ?? '');
    }
    if (config.tags != null) doc.setIn(['stencil', 'config', 'tags'], config.tags);
    return { ...file, content: doc.toString({ lineWidth: 0 }) };
  });
  return { stencilId: config.id, serial: config.serial, files, config, createOnly };
}
