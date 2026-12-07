import type { ReactNode } from 'react';

export function Card({ title, wide, children }: { title: string; wide?: boolean; children: ReactNode }) {
  return (
    <section className={`card${wide ? ' card-wide' : ''}`}>
      <h2>{title}</h2>
      {children}
    </section>
  );
}
