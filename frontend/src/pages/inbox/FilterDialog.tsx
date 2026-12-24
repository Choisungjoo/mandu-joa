import { Button } from '@mantine/core';
import { IconStarFilled } from '@tabler/icons-react';
import type { ReactNode } from 'react';
import { DATES, daysAgo, noFilters, REPLIES, type Filters } from '../../data/filters';
import { Dialog } from '../../ui/bits';

function Choices<T extends string | number>({ label, options, on, onPick }: {
  label: string; options: [T, ReactNode][]; on: (value: T) => boolean; onPick: (value: T) => void;
}) {
  return (
    <div className="fg" role="group" aria-label={label}>
      <h3>{label}</h3>
      <div className="pills">
        {options.map(([value, text]) => <button key={value} type="button" aria-pressed={on(value)} onClick={() => onPick(value)}>{text}</button>)}
      </div>
    </div>
  );
}

/** Rating, date written and reply (ADR 0010, amendment 2026-12-24). A choice applies at once. */
export function FilterDialog({ opened, onClose, filters: f, onChange }: {
  opened: boolean; onClose: () => void; filters: Filters; onChange: (f: Filters) => void;
}) {
  const star = (n: number): [number, ReactNode] => [n, <span key={n} className="n-star" aria-label={`${n} ${n === 1 ? 'star' : 'stars'}`}>{n}<IconStarFilled size={13} aria-hidden="true" /></span>];
  return (
    <Dialog opened={opened} onClose={onClose} title="Filter">
      <Choices label="Rating" options={[1, 2, 3, 4, 5].map(star)} on={(n) => f.stars.includes(n)}
               onPick={(n) => onChange({ ...f, stars: f.stars.includes(n) ? f.stars.filter((x) => x !== n) : [...f.stars, n] })} />
      <Choices label="Date written" options={DATES} on={(v) => f.date === v} onPick={(date) => onChange({ ...f, date })} />
      {f.date === 'pick' && (
        <div className="dates">
          <label>From<input type="date" value={f.from} max={f.to} onChange={(e) => e.currentTarget.value && onChange({ ...f, from: e.currentTarget.value })} /></label>
          <label>To<input type="date" value={f.to} min={f.from} max={daysAgo(0)} onChange={(e) => e.currentTarget.value && onChange({ ...f, to: e.currentTarget.value })} /></label>
        </div>
      )}
      <Choices label="Reply" options={REPLIES} on={(v) => f.reply === v} onPick={(reply) => onChange({ ...f, reply })} />
      <div className="acts">
        <Button variant="outline" onClick={() => onChange(noFilters())}>Clear</Button>
        <Button onClick={onClose}>Show reviews</Button>
      </div>
    </Dialog>
  );
}
