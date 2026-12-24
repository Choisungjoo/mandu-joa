// Mirrors com.example.mandujoa.application.status.DatabaseStatus (served by /api/status/database).

export type Health = 'OK' | 'WARNING' | 'DOWN';

export interface Pool {
  active: number;
  idle: number;
  total: number;
  max: number;
  waiting: number;
}

export interface Connection {
  up: boolean;
  error: string | null;
  latencyMs: number | null;
  serverVersion: string | null;
  databaseName: string | null;
  databaseSizeBytes: number | null;
  serverStartedAt: string | null;
  pool: Pool | null;
}

export interface Migration {
  version: string | null;
  description: string;
  state: string;
  installedOn: string | null;
  executionTimeMs: number | null;
}

export interface Migrations {
  currentVersion: string | null;
  applied: number;
  pending: number;
  failed: number;
  items: Migration[];
  error: string | null;
}

export interface TableStat {
  name: string;
  estimatedRows: number;
  totalBytes: number;
  lastAnalyzedAt: string | null;
}

export interface ProviderRetention {
  code: string;
  displayName: string;
  contentRetentionDays: number | null;
  disconnectedPurgeDays: number;
  liveRecords: number;
  purgedRecords: number;
  dueForPurge: number;
}

export interface Retention {
  enabled: boolean;
  cron: string;
  nextRunAt: string | null;
  lastRunAt: string | null;
  lastRunResult: 'completed' | 'failed' | 'skipped' | null;
  lastRunCounts: Record<string, number> | null;
  lastRunError: string | null;
  providers: ProviderRetention[];
  syncRunDays: number;
  syncErrorDays: number;
  auditEventDays: number;
}

export interface RecentError {
  occurredAt: string;
  providerCode: string | null;
  errorCode: string | null;
  httpStatus: number | null;
  message: string;
}

export interface Sync {
  pollingConfigs: number;
  enabledConfigs: number;
  dueNow: number;
  failingConfigs: number;
  runsLast24h: Record<string, number>;
  errorsLast24h: number;
  recentErrors: RecentError[];
}

// Mirrors com.example.mandujoa.application.sync.ConnectionsView (served by /api/sync/connections).

export interface AccountRow {
  id: string;
  organizationName: string;
  providerCode: string;
  providerName: string;
  externalAccountId: string;
  displayName: string | null;
  status: 'ACTIVE' | 'REAUTH_REQUIRED' | 'DISCONNECTED' | 'ERROR';
  lastCheckedAt: string | null;
  lastSyncedAt: string | null;
}

export interface ConfigurationRow {
  id: string;
  accountId: string;
  resourceType: 'LOCATIONS' | 'REVIEWS' | 'INTERACTIONS';
  locationName: string | null;
  locationStatus: string | null;
  enabled: boolean;
  intervalSeconds: number;
  nextRunAt: string;
  lastRunAt: string | null;
  lastSuccessAt: string | null;
  consecutiveFailures: number;
  running: boolean;
  lastRunStatus: 'RUNNING' | 'SUCCEEDED' | 'PARTIAL' | 'FAILED' | null;
  lastError: string | null;
}

export interface RunRow {
  id: string;
  accountId: string;
  configurationId: string | null;
  resourceType: string;
  locationName: string | null;
  trigger: 'SCHEDULED' | 'MANUAL' | 'WEBHOOK';
  status: 'RUNNING' | 'SUCCEEDED' | 'PARTIAL' | 'FAILED';
  startedAt: string;
  finishedAt: string | null;
  fetched: number;
  created: number;
  updated: number;
}

export interface OAuthAttempt {
  id: string;
  providerCode: string;
  status: 'PENDING' | 'USED' | 'CONNECTED' | 'FAILED' | 'EXPIRED';
  errorCode: string | null;
  errorMessage: string | null;
  accountsFound: number | null;
  createdAt: string;
  completedAt: string | null;
}

/** How an account is doing, decided on the server (ConnectionsView.State). */
export type AccountState = 'CONNECTED' | 'FIRST_CHECK' | 'RECONNECT' | 'FAILING' | 'DISCONNECTED';

export interface AccountView {
  account: AccountRow;
  configurations: ConfigurationRow[];
  state: AccountState;
  /** The oldest last success among its syncs, so a silent location cannot hide behind the others. */
  lastSuccessAt: string | null;
  canReconnect: boolean;
  canDisconnect: boolean;
}

/** A failed sync of the last 7 days. */
export interface ProblemRow {
  id: string;
  accountId: string;
  locationName: string | null;
  occurredAt: string;
  errorCode: string | null;
  message: string;
}

export interface Connections {
  accounts: AccountView[];
  recentRuns: RunRow[];
  googleConnectAvailable: boolean;
  oauthAttempts: OAuthAttempt[];
  recentProblems: ProblemRow[];
}

export interface Activity {
  occurredAt: string;
  actorType: 'USER' | 'SYSTEM' | 'PROVIDER';
  actorLabel: string | null;
  action: string;
  entityType: string | null;
  entityId: string | null;
  details: string | null;
}

export interface DatabaseStatus {
  checkedAt: string;
  health: Health;
  warnings: string[];
  connection: Connection;
  migrations: Migrations | null;
  tables: TableStat[];
  retention: Retention;
  sync: Sync | null;
  recentActivity: Activity[];
}

// Mirrors com.example.mandujoa.application.replies.RepliesView (served by /api/replies, ADR 0006 and 0007).

export type PublicationStatus = 'QUEUED' | 'IN_PROGRESS' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED';

export interface Publication {
  id: string;
  organizationId: string;
  draftId: string;
  reviewId: string;
  kind: 'PUBLISH' | 'DELETE';
  status: PublicationStatus;
  idempotencyKey: string;
  attemptCount: number;
  nextAttemptAt: string | null;
  publishedBody: string | null;
  externalReplyId: string | null;
  publishedAt: string | null;
  lastErrorCode: string | null;
  lastErrorMessage: string | null;
  createdAt: string;
}

export interface CurrentReply {
  body: string | null;
  at: string | null;
  /** Google's moderation of the reply: PENDING, APPROVED or REJECTED. */
  moderationState: string | null;
  policyViolation: string | null;
  removedAt: string | null;
}

export interface ReplyRow {
  reviewId: string;
  locationId: string;
  providerCode: string;
  providerName: string;
  locationName: string | null;
  hasVoiceOfMerchant: boolean;
  locationStatus: string;
  accountStatus: string;
  reviewerName: string | null;
  reviewerAnonymous: boolean;
  starRating: number | null;
  comment: string | null;
  contentPurged: boolean;
  reviewCreatedAt: string | null;
  reviewUpdatedAt: string | null;
  replyStatus: 'ANSWERED' | 'UNANSWERED';
  reply: CurrentReply | null;
  latestPublication: Publication | null;
  replyPublishedHere: boolean;
}

/** Where a review stands, decided on the server (ReplyState). */
export type ReplyState = 'WAITING' | 'PUBLISHING' | 'NOT_SENT' | 'NOT_ACCEPTED' | 'PUBLISHED' | 'ANSWERED';

export interface ReviewReplyView {
  review: ReplyRow;
  state: ReplyState;
  needsReply: boolean;
  publishBlockedReason: string | null;
  canDeleteReply: boolean;
}

export interface PublicationRow {
  publication: Publication;
  providerCode: string;
  locationName: string | null;
  reviewerName: string | null;
  starRating: number | null;
}

export type ReplyFilter = 'ALL' | 'UNANSWERED' | 'REJECTED' | 'PROBLEMS';

// Mirrors ReplyStore.LocationRating: the provider's own figures for a location (ADR 0008).
export interface LocationRating {
  locationId: string;
  name: string | null;
  providerCode: string;
  averageRating: number | null;
  totalReviewCount: number | null;
  fetchedAt: string | null;
  hasVoiceOfMerchant: boolean;
  voiceOfMerchantReason: string | null;
}

export interface Replies {
  locations: LocationRating[];
  publishMode: string;
  publishRefusals: Record<string, string>;
  maxReplyBytes: number;
  counts: { inFlight: number; failedLast7Days: number };
  reviews: ReviewReplyView[];
  recentPublications: PublicationRow[];
}
