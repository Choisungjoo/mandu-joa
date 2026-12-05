# Google fixtures (proposal for ADR 0006 step 2)

Target location: `src/test/resources/google/`. Values are fake; shapes follow the reference pages listed in ADR 0006 §9 (checked 2026-12-04).

| File | Call it answers | Source of the shape |
|---|---|---|
| `accounts-list-page1.json`, `-page2.json` | `GET mybusinessaccountmanagement.googleapis.com/v1/accounts` (page 2 via `pageToken=acc-page-2`) | Account Management v1 `Account`, `accounts.list` |
| `locations-list-page1.json`, `-page2.json` | `GET mybusinessbusinessinformation.googleapis.com/v1/{account}/locations?readMask=name,title,storefrontAddress,phoneNumbers,websiteUri,metadata` (page 2 via `loc-page-2`) | Business Information v1 `Location`, `locations.list` |
| `voice-of-merchant-state-9002.json` | `GET mybusinessverifications.googleapis.com/v1/locations/9002/VoiceOfMerchantState` | Verifications v1 `VoiceOfMerchantState` |
| `reviews-list-page1.json`, `-page2.json` | `GET mybusiness.googleapis.com/v4/{account}/locations/9001/reviews` (page 2 via `rev-page-2`) | v4 `Review`, `ReviewReply`, `reviews.list` |
| `update-reply-response.json` | `PUT …/reviews/{id}/reply` | v4 `ReviewReply` |
| `delete-reply-response.json` | `DELETE …/reviews/{id}/reply` | v4 `deleteReply` ("empty JSON object") |
| `error-401/403/404/429/500.json` | any call | Google's standard API error envelope `{"error":{"code","message","status"}}` (Google API design guide / `google.rpc.Status`), **not** shown on the Business Profile pages |
| `oauth-token-exchange.json`, `oauth-token-refresh.json`, `oauth-invalid-grant.json` | `POST oauth2.googleapis.com/token` | Google OAuth 2.0 web-server flow / RFC 6749, **not** on the Business Profile pages |

## What the data covers

- **Accounts:** 2 pages; a `PERSONAL` owner account and a `LOCATION_GROUP` manager account.
- **Locations:** `locations/9001` (Gangnam) with `metadata.hasVoiceOfMerchant = true` → gets review configs; `locations/9002` (Hongdae) with `false` → `VoiceOfMerchantState` says `verify.hasPendingVerification = true`, no review call.
- **Reviews (location 9001), newest `updateTime` first, 2 pages, 6 reviews:**

| reviewId | starRating | Reviewer | Reply | reviewReplyState |
|---|---|---|---|---|
| AbFvOqkR5 | FIVE | named | yes | APPROVED |
| AbFvOqkR4 | FOUR | named | yes | PENDING |
| AbFvOqkR3 | THREE | anonymous (no name or photo) | yes | REJECTED + `policyViolation: GENERIC_VIOLATION` |
| AbFvOqkR2 | TWO | named | no | — |
| AbFvOqkR1 | ONE | named | no | — |
| AbFvOqkR0 | STAR_RATING_UNSPECIFIED | anonymous | no, and no comment | — |

  `averageRating` 3.0 (the five rated reviews), `totalReviewCount` 6. For early-stop tests: with `updatedSince = 2026-11-29T08:00:00Z` the adapter stops at `AbFvOqkR3` on page 1 (returns R5, R4) and never requests page 2; with `2026-11-29T00:00:00Z` every review on page 1 is newer, so page 2 is requested and the adapter stops at its first review (`AbFvOqkR2`), returning nothing from it.
- **Reply update** returns `reviewReplyState: PENDING` (a fresh reply awaits moderation).
- **429:** pair the body with a `Retry-After: 30` response header in the WireMock stub; the header is not part of the JSON.

## Deliberately left out

- `reviewMediaItems` (out of scope in ADR 0006).
- Fields not shown on the reference pages, e.g. `Location.metadata.placeId` / `mapsUri`, `ReviewReply` input fields other than `comment`.
- `id_token` in OAuth responses (we do not request `openid`).
