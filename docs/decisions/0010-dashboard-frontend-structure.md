# 0010. Dashboard frontend structure

- **Status:** Accepted (2026-12-17)
- **Date:** 2026-12-15
- **Ticket:** 5 — Review Management Dashboard (Stage 2)
- **Plan:** [docs/plans/0009-review-management-dashboard.md](../plans/0009-review-management-dashboard.md)

## Context

The `/app/` screens of Ticket 4 were built to check behaviour during development:

- one page with two cards (Connections, Replies);
- no navigation and no login;
- desktop only;
- internal codes shown as they are.

Ticket 5 asks for a responsive dashboard "using the existing frontend approach where practical". The owner wants real product screens for small-business owners and staff, with analytics later in the ticket.

## Decision

### 1. React stays

- The dashboard remains a React 18 + Vite + TypeScript app served under `/app/`.
- **Why React and not Thymeleaf + htmx:**
  - React is the ticket's existing approach.
  - The planned analytics keep a lot of state in the browser: filters driving several charts at once.
  - The owner wants to learn this stack.
- The usual cost of React, rules written twice, is removed by §2.

### 2. Rules live on the server only

- Permission, publish policy, retention, aggregation and validity decisions are made in Kotlin.
  - A view carries the server's answer: a `blockedReason` per action, as `publishBlockedReason` does today.
  - The browser shows that answer and never works it out itself.
- The browser keeps only conveniences: typed text, selected filters, open panels, chart hover, a byte counter while typing. The server checks again on submit.
- **Enforced by a test.** `FrontendRulesTest` scans `frontend/src` and fails if code compares role names (`OWNER`, `ADMIN`, `MANAGER`, `VIEWER`) or provider codes to decide what a user may do. Provider codes are allowed only in the labels and icons module.

### 3. Pages and routing

- `react-router`, one route per page. `UserScreensController` forwards every `/app/**` address that is not a built file to `index.html`.
- Pages:

| Page | Address | When |
|---|---|---|
| Login | `/app/login` | Stage 1 |
| Overview | `/app/` | Stage 5 |
| Inbox | `/app/inbox`, `/app/inbox/:id` | Stage 3 |
| Connections | `/app/connections` | Stage 4 |
| Analytics, Locations, Activity log, Settings | later pages | roadmap (B, J) |

- Overview only summarizes and links: each count opens the Inbox with a filter, and each warning opens Connections. No work is done on the Overview.
- The old addresses `/app/connections` and `/app/replies` lead to the new pages.

### 4. Layout

- **Desktop:** a left sidebar lists the pages.
  - A page that needs attention is tinted in a status colour: yellow for "needs attention", red for "failed".
  - It shows a count where one helps, for example Inbox 3.
  - No "!" marks.
- **Phone (below 768 px):**
  - one column, with bottom tabs;
  - filters open in a sheet;
  - an Inbox item opens on its own screen.
- **Breakpoints:** 768 px and 1200 px. Touch targets are at least 44 px.

### 5. Theme tokens

- Colours, type sizes, spacing and radii are CSS custom properties defined in one file (`theme.css`). Components use only those.
- Accessibility settings come after Ticket 5: a colour-blind palette and font size, as Settings options. They will change token values only.

### 6. Words on screen

- **Language:** English. The Korean patch comes after Ticket 5.
- **Errors in plain words first:** "Your Google connection expired. Reconnect." The raw code and message are one click away. They are never the headline.

## Architecture tests

At the merge of Stage 2 and again at the end of Ticket 5:

1. **Routes:** every page address and a deep link (`/app/inbox/<id>`) return the app. Built files are served as files. The old addresses lead to the new pages.
2. **Rules on the server:** `FrontendRulesTest` (§2) passes.
3. **Build:** `npm run build` (type check included) passes inside the Docker build.

## Alternatives considered

- **Thymeleaf + htmx:** a good fit for list-and-form screens, with login and CSRF almost free. Not chosen for the reasons in §1. It stays an option for a page with no client state if one appears.
- **A component library (MUI, Mantine, shadcn/ui):** not decided here. The visual design waits for the owner's template choice. Whatever is chosen must read the tokens of §5.
- **Separate pages for "New" and "Needs reply":** rejected. They are Inbox filters, so the list, detail and editor exist once.

## Consequences

- One new dependency, `react-router`.
- The Connections card of Ticket 4 moves into the Connections page. The Replies card is replaced by the Inbox.
- Pages can be added later in Ticket 5 without changing the shell.
