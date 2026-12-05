// Mirrors com.example.helloworld.application.status.DatabaseStatus (served by /api/status/database).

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

// Mirrors com.example.helloworld.application.sync.ConnectionsView (served by /api/sync/connections).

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

export interface Connections {
  accounts: { account: AccountRow; configurations: ConfigurationRow[] }[];
  recentRuns: RunRow[];
  googleConnectAvailable: boolean;
  oauthAttempts: OAuthAttempt[];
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
