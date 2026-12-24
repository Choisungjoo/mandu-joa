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

## Amendments

### 2026-12-17: design template, Mantine, and the responsive criteria (owner's decision)

The owner chose the visual reference and the responsive rules before Stage 2. They change §1, §4, §5 and the component-library alternative as follows.

**1. Visual reference, not a copy.**
- Reference: design-sparx's Mantine analytics dashboard (github.com/design-sparx/mantine-analytics-dashboard). It has a dark sidebar, a blue accent and a card dashboard.
- Its license is MIT (checked 2026-12-17: "Copyright (c) 2023 Kelvin Kiprop"). It is a Next.js app, so none of its code or file structure is taken over. Our layout and colours are rebuilt in our own Vite + React app, with the template as a picture to look at.
- If any of its code is ever copied, its MIT notice is kept with it.

**2. Mantine is the component library.**
- `@mantine/core` and `@mantine/hooks` join the frontend. They supply the layout shell (`AppShell`), drawers, sheets, forms and dialogs.
- Mantine 9 needs React 19, so Stage 2 moves the app from React 18 to React 19 (§1 otherwise unchanged).
- **§5, the tokens:** the theme is one file, `theme.ts`, built with Mantine's `createTheme`. It holds colours, font sizes, spacing and radii, and Mantine turns them into CSS variables. Components use the theme only, never fixed values. The later Settings options (font size, colour-blind palette) change theme values only, so they apply on phones too.

**3. Phone layout (§4).**
- The bottom tabs stay: Overview, Inbox, Analytics, More. **More** opens a drawer with the other pages, like the template's menu.
- The top bar on a phone shows only the page title and notifications.
- **Overview on a phone:** the top shows only three large numbers, "needs reply N", "new N" and "failed N". (Since 2026-12-23 "needs reply" and "new" are lists without a number, ADR 0012 §5.) Stat cards sit in a 2×2 grid.
- **Inbox on a phone:** the table becomes a list of cards. An item opens a full-screen detail.
- **Touch:** targets are at least 44 px. The reply box and the Publish button stay visible above the keyboard. The publish confirmation (ADR 0011) is a bottom sheet on a phone and a dialog on a desktop.
- **Desktop:** the sidebar, and wide tables.

**4. How it is checked.**
- Every PR from Stage 2 on carries screenshots at 375, 768 and 1280 px.
- The Playwright E2E of the plan (sign in → Inbox → reply) also runs at phone size.

**5. Mobile app.**
- Ticket 5 stays a responsive web app.
- A PWA (home-screen icon, full screen) is a possible follow-up, not decided. A native app is out of scope.

### 2026-12-23: page content and the Calm look (owner's decision)

The owner chose what each page shows and how it looks, on a clickable sample with made-up data. Where this differs from §3, §4 or the amendment of 2026-12-17, this one counts. Since 2026-12-24 the app's frame has the look (menu, sheet, colours, font, buttons, phone tabs); each page follows in its own Stage.

**1. Rules for every page.**
- At most four blocks on a first screen.
- One accent colour. Other colours are only for ratings and status.
- Quiet when all is well: problems appear only when there are any.
- On a phone the blocks stack in order of importance.

**2. What each page shows.**

| Page | Content |
|---|---|
| Overview | three reviews to answer first (failed replies, then low ratings, then the newest), the rating of each store, three new reviews, problems only if any, one very small chart |
| Inbox | the list, the thread with nested replies, the reply box, the store's rating in one line; no charts |
| Analytics | a one-line summary, the trend, by platform and by store, the replies we published; nothing computed from Google reviews |
| Locations | the ratings per platform, the connected platforms, the managed switch |
| Connections | accounts to reconnect first, state and last check, how often to check; error codes folded |
| Activity log | who did what and when, in plain words, with filters; automatic checks hidden by default, problems always shown |
| Settings | people and roles, the own account, the display mode |

- **The small chart on the Overview** gives only the gist in one sentence, for example "More low ratings than usual, mostly in Seongsu", and leads to Analytics. It has no axis, legend or numbers, and leaves Google out (ADR 0012 §5).
- **Overview on a phone:** store ratings, answer first, the small chart, new reviews. This replaces the three large numbers and the 2×2 grid.

**3. Frame.**
- The menu stays: a sidebar on a desktop, bottom tabs and More on a phone.
- On Overview, Inbox and Analytics the stores' ratings are tabs at the top, and the page follows the chosen store. The other four pages have no store tabs.
- A menu item shows a dot instead of a tint or a count: accent for "something to answer", yellow for "needs attention", red for "failed".

**4. The Calm look.**
- Soft blue-grey ground, one light sheet with large corners, no boxes inside boxes. No pure white.
- Font: Pretendard.
- Light, dark, or the same as the device. The switch sits above the account, and in Settings.
- Main colours, as in `theme.ts` (values and meanings settled by the owner on 2026-12-24, after the colour roles of Material Design):

| Token | Light | Dark | Means |
|---|---|---|---|
| ground | `#e2e8f7` to `#dce3f1` | `#0b111c` to `#040b18` | |
| sheet | `#f9fbff` | `#141b2b` | |
| field | `#edf1fa` | `#212838` | |
| line | `#d7ddec` | `#3a404c` | |
| text, second text | `#141b2b`, `#484e5a` | `#e4e8f1`, `#bbc1cf` | |
| accent (blue) | `#3049d3` | `#b4bdfe` | something to do or to press |
| failure (red) | `#c61025` | `#ffa498` | a problem, or a rating below 3 |
| warning (amber) | `#d97716` | `#ffa860` | needs attention |
| star (yellow) | `#fbb616` | `#fbb616` | only the stars |
| connected (green) | `#2c814a` | `#6fc285` | only the small mark of a connected account |

- Each colour has one meaning. A rating of 3 and up is in the text colour on a neutral tile; only a rating below 3 has a colour.

**5. What waits for a later Stage.**
- The small chart needs statistics, which Part 1 does not compute. It arrives with the analytics (plan 0009, piece B). Until then the Overview leaves its place out.
- The managed switch belongs to Locations. Stage 4 builds a small Locations page for it (amendment of 2026-12-24).

**6. Not chosen.**
- Two other looks on the same layout: Bold (indigo ground) and Pop (a colour per store). The owner chose Calm, which uses the least colour.

### 2026-12-24: the minimum list checked against the design (decided by review, at the owner's request)

The owner named the minimum the dashboard must meet: the ticket's Overview, Review Inbox and Integration Settings lists. The design of 2026-12-23 fell short in a few places. A requirements, a design and an engineering review agreed on these additions. Simplicity never removes an item of the minimum list.

**1. Overview.**
- **Connections and last check, in one line** that opens Connections:
  - all well: the platform icons and "4 platforms connected. Last checked 4 min ago", as the last line;
  - a sign-in ended: "Reconnect Facebook. Last checked 2 h ago", under "Answer these first" in the warning colour;
  - checks failing: "Naver could not be checked. Last checked 2 h ago"; several: "2 platforms need attention"; none yet: "Connect your first platform".
- **The time is the oldest last successful check** among the enabled syncs of managed locations, so one silent platform cannot hide behind the others. A problem line uses that platform's own time.
- **Every platform's rating:** a store's tab keeps the large Google rating and adds a small line for another platform, "Naver 4.5 (2,310)". Each is shown as the platform sends it; nothing is added up (ADR 0012 §5).
- The list of new reviews is titled "New" and follows ADR 0012 §1 (since the last visit).

**2. Inbox.**
- **Filter** button beside the platform choice, a dialog on a desktop and a bottom sheet on a phone: Rating (1 to 5, several), Date written (any time, today, last 7 days, last 30 days, chosen dates), Reply (any, not answered, answered). Active filters are chips that can be removed. A reply the platform did not accept counts as not answered.
- **Publication status is a tag, not a filter on screen:** Publishing, Not sent, Not accepted, Published. "Published" stays on a reply this app sent; a reply written elsewhere shows "Answered". The API keeps the Publication filter of ADR 0012 §3.

**3. Connections.**
- "Problems this week" stays open. Below it, folded, "Recent checks": one row per stored run with its time, store and result, five at a time. Runs of several stores are not merged, because the stored runs do not say which belong together.
- "Choose stores" leads to Locations. Disconnect asks for confirmation.

**4. Locations.**
- Shows the oldest check too, or the platform that has a problem.
- Built in two steps: a small page in Stage 4 (list and managed switch), the rest in Stage 11.

**5. Still to decide, before Stage 6.** How one shop is linked across platforms. Today each platform's location is its own row, so two ratings on one store tab, or one row per shop on Locations, needs that link. Until then each platform location stands on its own.
