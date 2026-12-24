import type { PageDef } from '../shell/pages';
import { Empty, Page } from '../ui/bits';

/** A page whose roadmap piece has not landed yet: says what it will hold. */
export function LaterPage({ page }: { page: PageDef }) {
  return <Page title={page.label}><Empty title="Coming later"><p>{page.later}</p></Empty></Page>;
}
