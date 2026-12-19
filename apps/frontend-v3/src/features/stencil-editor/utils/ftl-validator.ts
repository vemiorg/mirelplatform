import type { ValidationError } from '../components/ErrorPanel';

/**
 * FreeMarker Template Language (FTL) の基本的な構文チェック
 */
export class FtlValidator {
  /**
   * FTLテンプレートの構文を検証
   */
  validate(content: string, fileName: string): ValidationError[] {
    const errors: ValidationError[] = [];
    // Keep locations stable while ignoring FTL comments. HTML comments are output text.
    const lines = content
      .replace(/<#--[\s\S]*?(?:-->|$)/g, (comment, offset) => {
        if (!comment.endsWith('-->'))
          errors.push({
            severity: 'error',
            message: '閉じられていないコメント',
            line: content.slice(0, offset).split('\n').length,
            file: fileName,
          });
        return comment.replace(/[^\n]/g, ' ');
      })
      .split('\n');
    errors.push(...this.checkDirectiveBalance(lines, fileName));
    errors.push(...this.checkVariableSyntax(lines, fileName));
    errors.push(...this.checkInterpolationSyntax(lines, fileName));

    return errors;
  }

  /**
   * ディレクティブの開始/終了タグのバランスをチェック
   */
  private checkDirectiveBalance(lines: string[], fileName: string): ValidationError[] {
    const errors: ValidationError[] = [];
    const stack: Array<{ directive: string; line: number }> = [];

    const tags =
      /<(\/?)#(if|list|macro|function|switch|assign|global|local|compress|escape|noescape|attempt)\b([^>]*)>/g;
    lines.forEach((line, index) => {
      for (const [, closing, directive, body] of line.matchAll(tags)) {
        if (!directive) continue;
        if (!closing) {
          if (
            body?.trimEnd().endsWith('/') ||
            (['assign', 'global', 'local'].includes(directive) && /[=]|\+\+|--/.test(body ?? ''))
          )
            continue;
          stack.push({ directive, line: index + 1 });
        } else if (stack.at(-1)?.directive === directive) stack.pop();
        else
          errors.push({
            severity: 'error',
            message: '対応する開始タグがありません: </#' + directive + '>',
            line: index + 1,
            file: fileName,
          });
      }
    });

    // 閉じられていないタグをエラーとして報告
    stack.forEach((item) => {
      errors.push({
        severity: 'error',
        message: `閉じられていないディレクティブ: <#${item.directive}>`,
        line: item.line,
        file: fileName,
      });
    });

    return errors;
  }

  /**
   * 変数参照の構文をチェック
   */
  private checkVariableSyntax(lines: string[], fileName: string): ValidationError[] {
    const errors: ValidationError[] = [];

    // ${variable} または ${variable?default} パターン
    const variablePattern = /\$\{([^}]*)\}/g;

    lines.forEach((line, lineIndex) => {
      const lineNumber = lineIndex + 1;
      let match;

      while ((match = variablePattern.exec(line)) !== null) {
        const expression = match[1];
        if (expression === undefined) continue;

        // 空の変数参照
        if (!expression.trim()) {
          errors.push({
            severity: 'error',
            message: '変数名が空です: ${}',
            line: lineNumber,
            column: match.index + 1,
            file: fileName,
          });
          continue;
        }
      }
    });

    return errors;
  }

  /**
   * 補間構文をチェック
   */
  private checkInterpolationSyntax(lines: string[], fileName: string): ValidationError[] {
    const errors: ValidationError[] = [];
    const fullContent = lines.join('\n');

    const withoutStrings = fullContent.replace(/'[^'\n]*'|"[^"\n]*"/g, (m) => ' '.repeat(m.length));

    // ${ と } のバランスをチェック
    let balance = 0;
    let interpolationStart = -1;

    for (let i = 0; i < withoutStrings.length; i++) {
      if (i < withoutStrings.length - 1 && withoutStrings[i] === '$' && withoutStrings[i + 1] === '{') {
        if (balance === 0) {
          interpolationStart = i;
        }
        balance++;
        i++; // Skip '{'
      } else if (withoutStrings[i] === '}' && balance > 0) {
        balance--;
      }
    }

    // 閉じられていない ${ がある場合のみエラー
    if (balance > 0) {
      // エラーが発生している行を特定
      let charCount = 0;
      for (let lineIndex = 0; lineIndex < lines.length; lineIndex++) {
        const line = lines[lineIndex];
        if (line === undefined) continue;
        charCount += line.length + 1; // +1 for newline
        if (charCount > interpolationStart) {
          errors.push({
            severity: 'error',
            message: '閉じられていない補間: ${',
            line: lineIndex + 1,
            file: fileName,
          });
          break;
        }
      }
    }

    return errors;
  }

  /**
   * よく使われる変数の存在チェック（オプション）
   */
  checkCommonVariables(content: string, expectedVars: string[]): ValidationError[] {
    const errors: ValidationError[] = [];
    const variablePattern = /\$\{([a-zA-Z_][\w.]*)/g;
    const usedVars = new Set<string>();

    let match;
    while ((match = variablePattern.exec(content)) !== null) {
      if (match[1]) {
        const parts = match[1].split('.');
        const varName = parts[0] || '';
        if (varName) {
          usedVars.add(varName);
        }
      }
    }

    expectedVars.forEach((varName) => {
      if (!usedVars.has(varName)) {
        errors.push({
          severity: 'info',
          message: `期待される変数が使用されていません: ${varName}`,
          file: 'template',
        });
      }
    });

    return errors;
  }
}

// シングルトンインスタンス
export const ftlValidator = new FtlValidator();
