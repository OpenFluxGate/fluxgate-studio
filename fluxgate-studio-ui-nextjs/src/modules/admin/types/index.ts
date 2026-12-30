// ============================================
// Types
// ============================================

export type RateAlgorithm = 'TOKEN_BUCKET' | 'SLIDING_WINDOW' | 'FIXED_WINDOW';

export interface RateBand {
  windowSeconds: number;
  capacity: number;
  label: string;
  algorithm: RateAlgorithm;
  /** Calendar quota period. It is read only and set only for calendar quota bands. */
  quotaPeriod?: string | null;
}

export type RuleScope = 'PER_IP' | 'PER_USER' | 'PER_API_KEY' | 'GLOBAL' | 'CUSTOM';
export type LimitExceedPolicy = 'REJECT_REQUEST' | 'WAIT_FOR_REFILL';

export interface Rule {
  id: string;
  name: string;
  enabled: boolean;
  scope: RuleScope;
  keyStrategyId: string;
  onLimitExceedPolicy: LimitExceedPolicy;
  bands: RateBand[];
  ruleSetId: string | null;
  tags: string[];
  attributes: Record<string, unknown>;
  /** Optimistic locking token; 0 for a rule that has not been saved yet. */
  version: number;
  /** Why services refuse the rule as it is stored. */
  problems?: string[];
}

/**
 * Per-field validation messages, keyed by form field name.
 *
 * Band fields use the `bands[<index>].<field>` key shape used by the server's
 * `ErrorResponse.details`.
 */
export type FieldErrors = Record<string, string>;

export interface Stats {
  totalRules: number;
  activeRules: number;
  disabledRules: number;
  totalRuleSets: number;
  lastUpdated: string;
}

export interface ThemeColors {
  // Backgrounds
  bg: string;
  bgSecondary: string;
  bgTertiary: string;
  bgCard: string;
  bgCardHover: string;
  bgInput: string;
  bgOverlay: string;
  bgGlow: string;

  // Borders
  border: string;
  borderHover: string;
  borderFocus: string;
  borderSubtle: string;

  // Text
  textPrimary: string;
  textSecondary: string;
  textTertiary: string;
  textMuted: string;
  textInverse: string;

  // Accents
  accent: string;
  accentBg: string;
  accentBgLight: string;
  accentBorder: string;

  // Status
  success: string;
  successBg: string;
  successBorder: string;
  warning: string;
  warningBg: string;
  warningBorder: string;
  danger: string;
  dangerBg: string;
  dangerBorder: string;
  info: string;
  infoBg: string;
  infoBorder: string;

  // Shadows
  shadow: string;
  shadowCard: string;
  shadowAccent: string;

  // Gradients
  gradientPrimary: string;
  gradientCard: string;
  gradientGlow: string;
}

export interface Theme {
  name: string;
  colors: ThemeColors;
}

export interface SimulationResult {
  allowed: boolean;
  consumed: number;
  remaining: number;
  /** True when the numbers were computed in the browser because the API call failed. */
  estimated?: boolean;
  bands: {
    label: string;
    capacity: number;
    windowSeconds?: number;
    algorithm?: string;
    available: number;
    consumed: number;
    remaining: number;
    exceeded: boolean;
  }[];
}

/** Stable composite identity without delimiter collisions. */
export function ruleIdentity(rule: Pick<Rule, 'id' | 'ruleSetId'>): string {
  return JSON.stringify([rule.ruleSetId, rule.id]);
}
