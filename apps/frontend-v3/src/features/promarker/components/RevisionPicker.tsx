import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@mirel/ui';
import type { ValueTextItems } from '../types/api';

export function RevisionPicker({
  serials,
  disabled,
  onChange,
}: {
  serials: ValueTextItems;
  disabled: boolean;
  onChange: (value: string) => void;
}) {
  const options = serials.items.filter((i) => i.value && i.value !== '*');
  return options.length > 1 ? (
    <Select value={serials.selected} onValueChange={onChange} disabled={disabled}>
      <SelectTrigger className="pm-revision" aria-label="版" data-testid="serial-select">
        <SelectValue />
      </SelectTrigger>
      <SelectContent>
        {options.map((item) => (
          <SelectItem key={item.value} value={item.value}>
            {item.text}
          </SelectItem>
        ))}
      </SelectContent>
    </Select>
  ) : (
    <code className="pm-revision" data-testid="serial-select">
      {serials.selected}
    </code>
  );
}
