import { EditorState } from '@codemirror/state';
import { yaml } from '@codemirror/lang-yaml';
import { java } from '@codemirror/lang-java';
import { html } from '@codemirror/lang-html';
import { linter, lintGutter } from '@codemirror/lint';
import { CompletionContext } from '@codemirror/autocomplete';
import { parseDocument } from 'yaml';
import { ftlValidator } from './ftl-validator';
import { freemarkerDecorator, freemarkerTheme } from './freemarker-decorator';
import type { ValidationError } from '../components/ErrorPanel';
import { StencilConfigSchema } from '../schemas';
import { settingsPath } from '../api/work';

const configSchema = StencilConfigSchema.partial().required({ id: true, name: true, serial: true });
export function inspectCode(path: string, text: string): ValidationError[] {
  if (path.endsWith('.ftl')) return ftlValidator.validate(text, path);
  const problem = (message: string, line = 1): ValidationError => ({
    severity: 'error',
    file: path,
    line,
    message,
  });
  if (path.endsWith('.json')) {
    try {
      JSON.parse(text);
    } catch (e) {
      const msg = e instanceof Error ? e.message : 'JSON の構文を確認してください。';
      return [problem(msg, Number(msg.match(/line (\d+)/)?.[1]) || 1)];
    }
  }
  if (path.endsWith('.yml')) {
    const doc = parseDocument(text);
    if (doc.errors.length)
      return doc.errors.map((err) => problem(err.message.split('\n')[0]!, err.linePos?.[0]?.line));
    if (path === settingsPath) {
      try {
        const cfg = doc.toJS({ maxAliasCount: 0 })?.stencil?.config;
        const result = configSchema.safeParse(cfg ?? {});
        if (result.success) return [];
        const lines = text.split('\n');
        return result.error.issues.map((issue) => {
          const key = issue.path[0];
          const at = lines.findIndex((l) => new RegExp('^\\s*' + String(key) + '\\s*:').test(l));
          const field = key ? 'stencil.config.' + String(key) : 'stencil.config';
          return problem(
            issue.code === 'invalid_type' ? field + ' に文字列を指定してください。' : issue.message,
            Math.max(1, at + 1),
          );
        });
      } catch {
        return [problem('設定ファイルの参照を確認してください。')];
      }
    }
  }
  return [];
}

export function language(
  path: string,
  variables: () => string[],
  report: (items: ValidationError[]) => void,
) {
  const mode = path.endsWith('.yml')
    ? yaml()
    : path.endsWith('.java.ftl')
      ? java()
      : /\.(html|xml)\.ftl$/.test(path)
        ? html()
        : [];
  function complete(context: CompletionContext) {
    const word = context.matchBefore(/[\w.]+/);
    if (!context.explicit && !context.matchBefore(/\$\{[\w.]*$/)) return null;
    return {
      from: word?.from ?? context.pos,
      options: variables().map((label) => ({ label, type: 'variable' })),
    };
  }
  const template = path.endsWith('.ftl')
    ? [
        freemarkerDecorator,
        freemarkerTheme,
        // Completion sources can also run when there is no embedded host language.
        EditorState.languageData.of(() => [{ autocomplete: complete }]),
      ]
    : [];
  return [
    mode,
    template,
    lintGutter(),
    linter(
      (view) => {
        const doc = view.state.doc;
        const errors = inspectCode(path, doc.toString());
        report(errors);
        return errors.map((e) => {
          const ln = doc.line(Math.max(1, Math.min(e.line ?? 1, doc.lines)));
          return { from: ln.from, to: ln.to, severity: e.severity, message: e.message };
        });
      },
      { delay: 320 },
    ),
  ];
}
