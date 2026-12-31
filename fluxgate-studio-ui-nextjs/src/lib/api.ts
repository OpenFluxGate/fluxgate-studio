/**
 * Admin API client.
 *
 * Every call goes through the Next.js route handler at `/api/proxy/...` (see
 * `src/app/api/proxy/[...path]/route.ts`), which attaches the Keycloak access token on the server.
 * The token is therefore never exposed to client-side JavaScript.
 */
import { type Branding } from './branding';
import { decisionEventParams, type DecisionEventQuery } from './decisionEvents';
import { isPolicy, type MenuId, type MenuPolicy } from './menuPolicy';

const API_BASE_PATH = '/api/proxy';

// API Response Types (matching Spring Boot DTOs)
export interface ApiRateBand {
  windowSeconds: number;
  capacity: number;
  label: string | null;
  /** Missing when the Admin API predates the algorithm field. */
  algorithm?: string;
  quotaPeriod?: string | null;
}

export interface ApiRule {
  id: string;
  name: string;
  enabled: boolean;
  scope: string;
  keyStrategyId: string;
  onLimitExceedPolicy: string;
  bands: ApiRateBand[];
  ruleSetId: string | null;
  tags: string[];
  attributes: Record<string, unknown>;
  /** Optimistic locking token, echoed back on update. */
  version: number;
  /** Why services refuse the rule as it is stored. Missing when they can load it. */
  problems?: string[];
}

/** What a rule set holds that its rules do not show. */
export interface ApiRuleSetStatus {
  /** Services that enforce published policies apply a change only after the next publication. */
  published: boolean;
  /** The number of keys on the deny list. The keys themselves stay in the Admin API. */
  deniedKeys: number;
}

export interface ApiPage<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
}

export interface ApiDashboardStats {
  totalRules: number;
  activeRules: number;
  disabledRules: number;
  totalRuleSets: number;
  lastUpdated: string;
}

export interface ApiBandSimulation {
  label: string | null;
  windowSeconds: number;
  capacity: number;
  algorithm?: string;
  available: number;
  consumed: number;
  remaining: number;
  exceeded: boolean;
}

export interface ApiSimulation {
  ruleId: string;
  requests: number;
  seconds: number;
  allowed: boolean;
  consumed: number;
  remaining: number;
  bands: ApiBandSimulation[];
}

export interface ApiImportResult {
  total: number;
  created: number;
  updated: number;
}

export interface CreateRuleRequest {
  id: string;
  name: string;
  enabled: boolean;
  scope: string;
  keyStrategyId: string;
  onLimitExceedPolicy: string;
  bands: { windowSeconds: number; capacity: number; label?: string; algorithm?: string }[];
  ruleSetId?: string;
  tags?: string[];
  attributes?: Record<string, unknown>;
}

export interface UpdateRuleRequest {
  name: string;
  enabled: boolean;
  scope: string;
  keyStrategyId: string;
  onLimitExceedPolicy: string;
  bands: { windowSeconds: number; capacity: number; label?: string; algorithm?: string }[];
  ruleSetId?: string;
  tags?: string[];
  attributes?: Record<string, unknown>;
  /** Optimistic locking token taken from the rule that was read before editing. */
  version: number;
}

class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
    /** Per-field messages from `ErrorResponse.details`, e.g. `["name: name is required"]`. */
    public details: string[] = [],
    /** Names a refusal that this console explains in its own words. */
    public code?: string
  ) {
    super(message);
    this.name = 'ApiError';
  }
}

const JSON_HEADERS: HeadersInit = { 'Content-Type': 'application/json' };

export const AUDIT_FAILED_EVENT = 'studio:audit-failed';

function notifyAuditFailure(response: Response): void {
  if (response.headers.get('x-studio-audit') === 'failed' && typeof window !== 'undefined') {
    window.dispatchEvent(new Event(AUDIT_FAILED_EVENT));
  }
}

export interface ApiMe {
  username: string;
  name: string;
  roles: string[];
  canWrite: boolean;
  menus?: MenuId[];
  menuPolicyUnavailable?: boolean;
}

export interface ApiBucket {
  start: number;
  allowed: number;
  rejected: number;
}

export interface ApiRuleSetSummary {
  ruleSetId: string;
  total: number;
  rejected: number;
  rejectRate: number;
  lastDecisionAt: number | null;
  trend: number[];
}

export interface ApiOverview {
  window: string;
  from: number;
  to: number;
  total: number;
  rejected: number;
  rejectRate: number;
  ruleSets: ApiRuleSetSummary[];
}

export interface ApiTimeseries {
  window: string;
  from: number;
  to: number;
  bucketMillis: number;
  buckets: ApiBucket[];
}

export interface ApiRejectedKey {
  k?: string | null;
  ruleSetId: string;
  key: string;
  masked: boolean;
  rejected: number;
  lastRejectedAt: number;
}

export interface ApiPrivateRejectedKey extends ApiRejectedKey {
  k: string;
}

export interface ApiLiveTraffic {
  serverTime: number;
  windowMillis: number;
  windows: {
    source: 'events' | 'starter';
    instance: string;
    ruleSetId: string;
    windowStart: number;
    windowMillis: number;
    allowed: number;
    rejected: number;
    keys: {
      k: string;
      kind: string;
      label: string;
      allowed: number;
      rejected: number;
      minRemaining: number | null;
      capacity: number | null;
    }[];
    others: { allowed: number; rejected: number };
    endpoints: { path: string; method: string; allowed: number; rejected: number }[];
    samples: {
      timestamp: number;
      k: string;
      kind: string;
      allowed: boolean;
      remainingTokens: number | null;
      capacity: number | null;
    }[];
  }[];
}

export async function fetchLiveTraffic(): Promise<ApiLiveTraffic> {
  return handleResponse<ApiLiveTraffic>(await fetch(`${API_BASE_PATH}/api/monitoring/live`));
}

export interface ApiKeyDecision {
  timestamp: number;
  ruleSetId: string | null;
  ruleId: string | null;
  endpoint: string | null;
  method: string | null;
  allowed: boolean;
  remainingTokens: number;
  retryAfterMs: number;
}

export type ApiKeyStatusName = 'ALLOWED' | 'BLOCKED' | 'RECOVERED';

export interface ApiKeyStatus {
  ruleSetId: string | null;
  status: ApiKeyStatusName;
  lastDecisionAt: number;
  lastAllowed: boolean;
  remainingTokens: number;
  blockedUntil: number | null;
  allowed: number;
  rejected: number;
}

export interface ApiKeyLookup {
  key: string;
  transform: string;
  window: string;
  from: number;
  to: number;
  bucketMillis: number;
  ruleSets: ApiKeyStatus[];
  buckets: ApiBucket[];
  recent: ApiKeyDecision[];
}

export interface ApiAuditEntry {
  id: string;
  at: string;
  actor: { subject: string | null; username: string; name: string };
  action: string;
  target: Record<string, unknown> | null;
  before: Record<string, unknown> | null;
  after: Record<string, unknown> | null;
  detail: Record<string, unknown> | null;
}

export interface AuditSearch {
  action?: string;
  actor?: string;
  q?: string;
  from?: number;
  to?: number;
  page: number;
  size: number;
}

export async function fetchMe(): Promise<ApiMe> {
  return handleResponse<ApiMe>(await fetch(`${API_BASE_PATH}/api/me`, { cache: 'no-store' }));
}

async function readMenuPolicy(response: Response): Promise<MenuPolicy> {
  const policy = await handleResponse<unknown>(response);
  if (!isPolicy(policy)) throw new ApiError(502, 'Invalid menu policy response.');
  return policy;
}

export async function fetchMenuPolicy(): Promise<MenuPolicy> {
  return readMenuPolicy(await fetch(`${API_BASE_PATH}/api/settings/menus`, { cache: 'no-store' }));
}

export async function saveMenuPolicy(policy: MenuPolicy): Promise<MenuPolicy> {
  return readMenuPolicy(
    await fetch(`${API_BASE_PATH}/api/settings/menus`, {
      method: 'PUT',
      headers: JSON_HEADERS,
      body: JSON.stringify(policy),
    })
  );
}

export type RangeParams = Record<string, string>;

export async function fetchOverview(range: RangeParams): Promise<ApiOverview> {
  const params = new URLSearchParams(range);
  return handleResponse<ApiOverview>(
    await fetch(`${API_BASE_PATH}/api/monitoring/overview?${params.toString()}`)
  );
}

export async function fetchTimeseries(
  range: RangeParams,
  ruleSetId?: string
): Promise<ApiTimeseries> {
  const params = new URLSearchParams(range);
  if (ruleSetId) params.set('ruleSetId', ruleSetId);
  return handleResponse<ApiTimeseries>(
    await fetch(`${API_BASE_PATH}/api/monitoring/timeseries?${params.toString()}`)
  );
}

export async function fetchTopRejected(
  range: RangeParams,
  limit = 20,
  ruleSetId?: string
): Promise<ApiRejectedKey[]> {
  const params = new URLSearchParams(range);
  params.set('limit', String(limit));
  if (ruleSetId) params.set('ruleSetId', ruleSetId);
  return handleResponse<ApiRejectedKey[]>(
    await fetch(`${API_BASE_PATH}/api/monitoring/top-rejected?${params.toString()}`)
  );
}

export async function fetchPrivateTopRejected(
  range: RangeParams,
  limit = 20,
  ruleSetId?: string
): Promise<ApiPrivateRejectedKey[]> {
  const params = new URLSearchParams(range);
  params.set('limit', String(limit));
  if (ruleSetId) params.set('ruleSetId', ruleSetId);
  return handleResponse<ApiPrivateRejectedKey[]>(
    await fetch(`${API_BASE_PATH}/api/monitoring/top-rejected-private?${params.toString()}`)
  );
}

export async function fetchKeyTransforms(): Promise<string[]> {
  return handleResponse<string[]>(await fetch(`${API_BASE_PATH}/api/keys/transforms`));
}

export async function lookupKey(request: {
  value: string;
  transform: string;
  window: string;
}): Promise<ApiKeyLookup> {
  return handleResponse<ApiKeyLookup>(
    await fetch(`${API_BASE_PATH}/api/keys/decisions`, {
      method: 'POST',
      headers: JSON_HEADERS,
      body: JSON.stringify(request),
    })
  );
}

export async function fetchAudit(search: AuditSearch): Promise<ApiPage<ApiAuditEntry>> {
  const params = new URLSearchParams({ page: String(search.page), size: String(search.size) });
  if (search.action) params.set('action', search.action);
  if (search.actor) params.set('actor', search.actor);
  if (search.q) params.set('q', search.q);
  if (search.from !== undefined) params.set('from', String(search.from));
  if (search.to !== undefined) params.set('to', String(search.to));
  return handleResponse<ApiPage<ApiAuditEntry>>(
    await fetch(`${API_BASE_PATH}/api/audit?${params.toString()}`)
  );
}

export async function fetchAuditEntry(id: string): Promise<ApiAuditEntry> {
  return handleResponse<ApiAuditEntry>(
    await fetch(`${API_BASE_PATH}/api/audit/${encodeURIComponent(id)}`)
  );
}

/** Public branding, read through a route that works before sign in. */
export async function fetchBranding(): Promise<Branding> {
  return handleResponse<Branding>(await fetch('/brand', { cache: 'no-store' }));
}

/** Replaces the logo and favicon. A null image restores the default. Admin only. */
export async function saveBranding(update: {
  logo: string | null;
  favicon: string | null;
}): Promise<Branding> {
  return handleResponse<Branding>(
    await fetch(`${API_BASE_PATH}/api/branding`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(update),
    })
  );
}

async function handleResponse<T>(response: Response): Promise<T> {
  notifyAuditFailure(response);
  if (!response.ok) {
    // Handle 401 Unauthorized - session might be expired
    if (response.status === 401) {
      throw new ApiError(401, 'Session expired. Please sign in again.');
    }

    const errorData = await response.json().catch(() => ({}));
    throw new ApiError(
      response.status,
      errorData.message || `HTTP ${response.status}`,
      Array.isArray(errorData.details) ? errorData.details : [],
      typeof errorData.code === 'string' ? errorData.code : undefined
    );
  }

  // Handle 204 No Content
  if (response.status === 204) {
    return undefined as T;
  }

  return response.json();
}

// Dashboard API
export async function fetchDashboardStats(): Promise<ApiDashboardStats> {
  const response = await fetch(`${API_BASE_PATH}/api/dashboard/stats`);
  return handleResponse<ApiDashboardStats>(response);
}

// Rules API
export async function fetchRules(ruleSetId?: string, signal?: AbortSignal): Promise<ApiRule[]> {
  const url = ruleSetId
    ? `${API_BASE_PATH}/api/rules?ruleSetId=${encodeURIComponent(ruleSetId)}`
    : `${API_BASE_PATH}/api/rules`;
  const response = await fetch(url, { signal });
  return handleResponse<ApiRule[]>(response);
}

/** Fetch a single page of rules. Returns the page envelope `{content, page, size, totalElements}`. */
export async function fetchRulesPage(
  page: number,
  size: number,
  ruleSetId?: string
): Promise<ApiPage<ApiRule>> {
  const params = new URLSearchParams({ page: String(page), size: String(size) });
  if (ruleSetId) {
    params.set('ruleSetId', ruleSetId);
  }
  const response = await fetch(`${API_BASE_PATH}/api/rules?${params.toString()}`);
  return handleResponse<ApiPage<ApiRule>>(response);
}

/** A missing selector preserves the legacy API; null explicitly selects unassigned rules. */
export function ruleUrl(id: string, ruleSetId?: string | null, suffix = ''): string {
  const path = `${API_BASE_PATH}/api/rules/${encodeURIComponent(id)}${suffix}`;
  if (ruleSetId === undefined) return path;
  if (ruleSetId !== null && ruleSetId.trim() === '') throw new Error('ruleSetId must not be empty');
  const query = new URLSearchParams(ruleSetId === null ? { unassigned: 'true' } : { ruleSetId });
  return `${path}?${query.toString()}`;
}

export async function fetchRuleById(id: string, ruleSetId?: string | null): Promise<ApiRule> {
  const response = await fetch(ruleUrl(id, ruleSetId));
  return handleResponse<ApiRule>(response);
}

/** Reject values that JSON.stringify would silently round or replace with null before a write. */
export function assertSafeRuleNumbers(rule: unknown): void {
  const visit = (value: unknown, path: string): void => {
    if (typeof value === 'number') {
      if (!Number.isFinite(value)) throw new Error(`${path} must be finite.`);
      if (Number.isInteger(value) && !Number.isSafeInteger(value)) {
        throw new Error(`${path} exceeds the safe integer range; use a lossless API client.`);
      }
    } else if (Array.isArray(value)) {
      value.forEach((entry, index) => visit(entry, `${path}[${index}]`));
    } else if (value !== null && typeof value === 'object') {
      Object.entries(value).forEach(([key, entry]) => visit(entry, `${path}.${key}`));
    }
  };
  visit(rule, 'rule');
  if (rule === null || typeof rule !== 'object') return;
  const fields = rule as Record<string, unknown>;
  if (
    fields.version !== undefined &&
    fields.version !== null &&
    (!Number.isSafeInteger(fields.version) || Number(fields.version) < 0)
  ) {
    throw new Error('version must be a nonnegative safe integer.');
  }
  if (Array.isArray(fields.bands)) {
    fields.bands.forEach((band, index) => {
      for (const field of ['capacity', 'windowSeconds']) {
        const value = band?.[field];
        if (!Number.isSafeInteger(value) || value < 1) {
          throw new Error(`bands[${index}].${field} must be a positive safe integer.`);
        }
      }
    });
  }
}

/** Somebody waits for this answer before saving, so it may not take long. */
export async function fetchRuleSetStatus(ruleSetId: string): Promise<ApiRuleSetStatus> {
  const query = new URLSearchParams({ ruleSetId });
  return handleResponse<ApiRuleSetStatus>(
    await fetch(`${API_BASE_PATH}/api/rule-set-status?${query.toString()}`, {
      signal: AbortSignal.timeout(5000),
    })
  );
}

/** A prepared change came with an address. The activity log tells that. */
export async function createRule(request: CreateRuleRequest, prepared = false): Promise<ApiRule> {
  assertSafeRuleNumbers(request);
  const response = await fetch(`${API_BASE_PATH}/api/rules${prepared ? '?prepared=true' : ''}`, {
    method: 'POST',
    headers: JSON_HEADERS,
    body: JSON.stringify(request),
  });
  return handleResponse<ApiRule>(response);
}

export async function updateRule(
  id: string,
  request: UpdateRuleRequest,
  ruleSetId?: string | null,
  prepared = false
): Promise<ApiRule> {
  assertSafeRuleNumbers(request);
  const url = ruleUrl(id, ruleSetId);
  const origin = prepared ? `${url.includes('?') ? '&' : '?'}prepared=true` : '';
  const response = await fetch(url + origin, {
    method: 'PUT',
    headers: { ...JSON_HEADERS, 'If-Match': String(request.version) },
    body: JSON.stringify(request),
  });
  return handleResponse<ApiRule>(response);
}

export async function deleteRule(id: string, ruleSetId?: string | null): Promise<void> {
  const response = await fetch(ruleUrl(id, ruleSetId), {
    method: 'DELETE',
  });
  return handleResponse<void>(response);
}

/** Switches a rule that still is as the person saw it. */
export async function toggleRule(
  id: string,
  ruleSetId: string | null,
  version: number
): Promise<ApiRule> {
  const response = await fetch(ruleUrl(id, ruleSetId, '/toggle'), {
    method: 'PATCH',
    headers: { 'If-Match': String(version) },
  });
  return handleResponse<ApiRule>(response);
}

export async function deleteRulesByRuleSetId(ruleSetId: string): Promise<{ deletedCount: number }> {
  const response = await fetch(
    `${API_BASE_PATH}/api/rules?ruleSetId=${encodeURIComponent(ruleSetId)}`,
    { method: 'DELETE' }
  );
  return handleResponse<{ deletedCount: number }>(response);
}

/** Download every rule as a JSON array, ready to be fed back into {@link importRules}. */
export async function exportRules(): Promise<string> {
  const response = await fetch(`${API_BASE_PATH}/api/rules/export`);
  if (!response.ok) await handleResponse<never>(response);
  return response.text();
}

/** Upsert a batch of rules. Admin only; the server validates every entry before writing. */
export async function importRules(rules: CreateRuleRequest[]): Promise<ApiImportResult> {
  rules.forEach(assertSafeRuleNumbers);
  const response = await fetch(`${API_BASE_PATH}/api/rules/import`, {
    method: 'POST',
    headers: JSON_HEADERS,
    body: JSON.stringify({ rules }),
  });
  return handleResponse<ApiImportResult>(response);
}

/** Server side dry-run: how many of `requests` requests spread over `seconds` would pass. */
export async function simulateRule(
  id: string,
  requests: number,
  seconds: number,
  ruleSetId?: string | null
): Promise<ApiSimulation> {
  const response = await fetch(ruleUrl(id, ruleSetId, '/simulate'), {
    method: 'POST',
    headers: JSON_HEADERS,
    body: JSON.stringify({ requests, seconds }),
  });
  return handleResponse<ApiSimulation>(response);
}

export { ApiError };

/** Restricted projection of persisted Mongo decision events. No raw key/IP/user/attributes. */
export interface ApiDecisionEvent {
  id: string;
  occurredAt: number;
  ruleSetId: string | null;
  ruleId: string | null;
  allowed: boolean;
  remainingTokens: number | null;
  retryAfterMillis: number | null;
}

export interface ApiDecisionEventPage {
  items: ApiDecisionEvent[];
  nextCursor: string | null;
}

export async function fetchDecisionEvents(
  query: DecisionEventQuery
): Promise<ApiDecisionEventPage> {
  const params = decisionEventParams(query);
  return handleResponse<ApiDecisionEventPage>(
    await fetch(`${API_BASE_PATH}/api/events?${params}`, { cache: 'no-store' })
  );
}
