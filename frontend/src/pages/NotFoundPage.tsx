import { Empty, Go, Page } from '../ui/bits';

export function NotFoundPage() {
  return <Page title="Page not found"><Empty title="There is no page at this address"><Go to="/app/">Go to the Overview</Go></Empty></Page>;
}
