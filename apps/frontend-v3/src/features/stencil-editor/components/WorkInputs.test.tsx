import { useState } from 'react';
import { render, screen, fireEvent } from '@testing-library/react';
import { it, expect } from 'vitest';
import { WorkInputs } from './WorkInputs';
it('言語は表示名で選び、JSON と項目入力を往復しても値を保つ', () => {
  function Form() {
    const [value, change] = useState('{}');
    return (
      <WorkInputs
        busy={false}
        value={value}
        change={change}
        files={{
          'stencil-settings.yml': `stencil:
  dataElement:
    - id: language
  dataDomain:
    - id: language
      type: select
      name: 言語
      value: ja
      options:
        - { value: ja, text: 日本語 }
        - { value: en, text: 英語 }`,
        }}
      />
    );
  }
  render(<Form />);
  const language = () => screen.getByRole('combobox', { name: '言語' });
  expect((language() as HTMLSelectElement).selectedOptions[0]?.text).toBe('既定値');
  fireEvent.change(language(), { target: { value: 'ja' } });
  fireEvent.click(screen.getByText('JSON 入力'));
  const raw = screen.getByLabelText('テスト入力（JSON）') as HTMLTextAreaElement;
  expect(JSON.parse(raw.value)).toEqual({ language: 'ja' });
  fireEvent.change(raw, { target: { value: '{"language":"en"}' } });
  fireEvent.click(screen.getByText('項目入力'));
  expect((language() as HTMLSelectElement).selectedOptions[0]?.text).toBe('英語');
  fireEvent.change(language(), { target: { value: '' } });
  fireEvent.click(screen.getByText('JSON 入力'));
  const reset = screen.getByLabelText('テスト入力（JSON）') as HTMLTextAreaElement;
  expect(JSON.parse(reset.value)).toEqual({});
  fireEvent.change(reset, { target: { value: '{"language":"unknown"}' } });
  expect((screen.getByText('項目入力') as HTMLButtonElement).disabled).toBe(true);
  expect(JSON.parse(reset.value)).toEqual({ language: 'unknown' });
});
