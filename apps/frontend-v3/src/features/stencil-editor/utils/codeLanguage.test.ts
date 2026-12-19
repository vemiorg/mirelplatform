import { describe, expect, it } from 'vitest';
import { inspectCode } from './codeLanguage';
import { checkHeader, settingsPath, withSerial } from '../api/work';
describe('作業版のコード検査', () => {
  it('FreeMarker の既定値や組み込み、出力先の HTML コメントを誤検出しない', () => {
    expect(
      inspectCode(
        'files/a.ftl',
        [
          '<#assign x = .data_model["message"]!"hello">',
          '${.now?string("yyyy-MM-dd")} ${x!"default"}',
          '<#-- ${} <#if a> --> <!-- output -->',
          '<#if x??>ok</#if>',
        ].join('\n'),
      ),
    ).toEqual([]);
    expect(inspectCode('files/a.ftl', '<#--\ncomment-->\n<#if x>')[0]?.line).toBe(3);
    expect(inspectCode('files/a.ftl', '\n${}')[0]?.line).toBe(2);
  });
  it('編集中の設定と JSON の問題を指摘する', () => {
    expect(
      inspectCode(settingsPath, 'stencil:\n  config:\n    id: /demo\n    name: demo\n    serial: 261220A'),
    ).toEqual([]);
    expect(
      inspectCode(settingsPath, 'stencil:\n  config:\n    id: /demo\n    name: demo\n    serial: abc')[0]
        ?.line,
    ).toBe(5);
    expect(inspectCode('schema.json', '{')).toHaveLength(1);
  });
  it('版番号だけを合わせてコメントや別ファイルを保つ', () => {
    const files = {
      [settingsPath]: 'stencil:\n  config:\n    id: /demo\n    serial: 261219A # rev\n',
      'files/a.ftl': 'saved',
    };
    expect(() => checkHeader(files, '/demo', '261220B')).toThrow(/serial/);
    const updated = withSerial(files, '261220B');
    expect(updated[settingsPath]).toContain('261220B # rev');
    expect(updated['files/a.ftl']).toBe('saved');
    expect(() => checkHeader(updated, '/demo', '261220B')).not.toThrow();
    expect(() => checkHeader(updated, '/other', '261220B')).toThrow(/id/);
  });
});
