import type {
  LimitExceedPolicy,
  RateAlgorithm,
  RateBand,
  Rule,
  RuleScope,
  Stats,
} from '@/modules/admin/types';

import type { ApiDashboardStats, ApiRateBand, ApiRule } from './api';

export function mapApiRuleToRule(apiRule: ApiRule): Rule {
  return {
    id: apiRule.id,
    name: apiRule.name,
    enabled: apiRule.enabled,
    scope: apiRule.scope as RuleScope,
    keyStrategyId: apiRule.keyStrategyId,
    onLimitExceedPolicy: apiRule.onLimitExceedPolicy as LimitExceedPolicy,
    bands: apiRule.bands.map(mapApiRateBandToRateBand),
    ruleSetId: apiRule.ruleSetId,
    tags: apiRule.tags || [],
    attributes: apiRule.attributes || {},
    version: apiRule.version ?? 0,
    problems: apiRule.problems ?? [],
  };
}

export function mapApiRateBandToRateBand(apiBand: ApiRateBand): RateBand {
  return {
    windowSeconds: apiBand.windowSeconds,
    capacity: apiBand.capacity,
    label: apiBand.label || '',
    // The engine reads a missing algorithm as the token bucket.
    algorithm: (apiBand.algorithm as RateAlgorithm | undefined) || 'TOKEN_BUCKET',
    quotaPeriod: apiBand.quotaPeriod ?? null,
  };
}

/** Sends only the band fields the Admin API accepts. The quota period stays read only. */
function mapRateBandToRequest(band: RateBand) {
  return {
    windowSeconds: band.windowSeconds,
    capacity: band.capacity,
    label: band.label,
    algorithm: band.algorithm,
  };
}

export function mapApiStatsToStats(apiStats: ApiDashboardStats): Stats {
  return {
    totalRules: apiStats.totalRules,
    activeRules: apiStats.activeRules,
    disabledRules: apiStats.disabledRules,
    totalRuleSets: apiStats.totalRuleSets,
    lastUpdated: apiStats.lastUpdated,
  };
}

export function mapRuleToCreateRequest(rule: Partial<Rule> & { id: string }) {
  return {
    id: rule.id,
    name: rule.name || '',
    enabled: rule.enabled ?? true,
    scope: rule.scope || 'PER_IP',
    keyStrategyId: rule.keyStrategyId || 'ip',
    onLimitExceedPolicy: rule.onLimitExceedPolicy || 'REJECT_REQUEST',
    bands: (rule.bands || []).map(mapRateBandToRequest),
    ruleSetId: rule.ruleSetId || undefined,
    tags: rule.tags || [],
    attributes: rule.attributes || {},
  };
}

export function mapRuleToUpdateRequest(rule: Partial<Rule>) {
  return {
    name: rule.name || '',
    enabled: rule.enabled ?? true,
    scope: rule.scope || 'PER_IP',
    keyStrategyId: rule.keyStrategyId || 'ip',
    onLimitExceedPolicy: rule.onLimitExceedPolicy || 'REJECT_REQUEST',
    bands: (rule.bands || []).map(mapRateBandToRequest),
    ruleSetId: rule.ruleSetId || undefined,
    tags: rule.tags || [],
    attributes: rule.attributes || {},
    version: rule.version ?? 0,
  };
}
