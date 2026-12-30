import {
  type RateAlgorithm,
  type RateBand,
  type Rule,
  type RuleScope,
} from '@/modules/admin/types';

import { assertSafeRuleNumbers } from './api';

/** The MCP server writes addresses with the same variable and the same value. */
export const CONSOLE_ADDRESS_VARIABLE = 'STUDIO_CONSOLE_URL';
export const CONSOLE_ADDRESS_EXAMPLE = 'https://studio.example.com';

/** Whether this console opens prepared changes. A wrong value is worth a different hint. */
export type PreparedChanges = 'on' | 'off' | 'wrong';

/** Compares the setting with the address that people use, which is the one of the sign in. */
export function readPreparedChanges(
  address: string | undefined,
  signInAddress: string | undefined
): PreparedChanges {
  const value = address?.trim();
  if (!value) return 'off';
  if (!URL.canParse(value)) return 'wrong';
  const { origin, href } = new URL(value);
  const own = signInAddress && URL.canParse(signInAddress) ? new URL(signInAddress).origin : origin;
  return href === `${origin}/` && origin === own ? 'on' : 'wrong';
}

/** The two pages that open a prepared change, named as in their addresses. */
export type PreparedKind = 'change' | 'new';

/** One thing that changes, written as in the address. */
interface Part {
  name: string;
  wanted: string;
  stored: string;
}

/**
 * A change of one rule that stands in the address of a page. The MCP server writes such addresses
 * for AI apps, but anybody else can write one too. So it is only a wish. An administrator reads it
 * and saves it or not.
 */
export type PreparedChange =
  | { kind: 'change'; ruleId: string; ruleSetId: string; version: number; parts: Part[] }
  | { kind: 'new'; rule: Rule };

export type OpenedChange =
  | { state: 'invalid' | 'missing' | 'exists' | 'saved' | 'outdated' | 'inexact' }
  | { state: 'ready'; rule: Rule | null; data: Rule };

/** The longest window that the MCP server writes. A far longer one makes services overflow. */
const MAX_WINDOW_SECONDS = 366 * 86_400;

/** The most limits that the MCP server sets in one address, and the most that it takes away. */
const MAX_LIMITS = 10;

const NO_LIMIT = 'none';
const STORED = 'was.';
const RULE_ID = /^[A-Za-z0-9_-]{1,128}$/;
const NUMBER = '[1-9][0-9]{0,15}';
const LIMIT_NAME = new RegExp(`^limit\\.(${NUMBER})$`);
const LIMIT = new RegExp(`^(${NUMBER})\\.(TOKEN_BUCKET|SLIDING_WINDOW|FIXED_WINDOW)$`);

/** What the key of a request is for each scope that a prepared rule can have. */
const KEY_STRATEGIES: Partial<Record<RuleScope, string>> = {
  PER_IP: 'ip',
  PER_USER: 'userId',
  PER_API_KEY: 'apiKey',
  GLOBAL: 'global',
};

const INVISIBLE = /[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}\p{DI}\p{NChar}]/u;

/** Some scripts and emoji need signs that show nothing. The MCP server accepts the same ones. */
const JOINED = new RegExp(
  [
    String.raw`(?<=\p{ExtPict})[\uFE0E\uFE0F]`,
    String.raw`(?<=\p{Emoji})[\uFE0E\uFE0F](?=\u20E3)`,
    String.raw`(?<=[\p{ExtPict}\p{EMod}\uFE0F])\u200D(?=\p{ExtPict})`,
    ...'Arab Deva Beng Guru Gujr Orya Taml Telu Knda Mlym Sinh'
      .split(' ')
      .map((script) => `(?<=\\p{sc=${script}})[\\u200C\\u200D](?=\\p{sc=${script}})`),
  ].join('|'),
  'gu'
);

/** Nobody can review a text of which a part does not show. */
function isReadable(text: string | undefined, limit: number): text is string {
  return (
    Boolean(text) &&
    text === text!.trim() &&
    [...text!].length <= limit &&
    !INVISIBLE.test(text!.replace(JOINED, ''))
  );
}

/** The CRC32 of an address without its last part, written as the MCP server writes it. */
export function checkValue(kind: PreparedKind, parts: [string, string][]): string {
  const text = [kind, ...parts.map(([name, value]) => `${name}=${value}`)].join('\n');
  let crc = ~0;
  for (const byte of new TextEncoder().encode(text)) {
    crc ^= byte;
    for (let bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0);
  }
  return (~crc >>> 0).toString(16).padStart(8, '0');
}

function readLimit(name: string, text: string): RateBand | null {
  const window = LIMIT_NAME.exec(name);
  const limit = LIMIT.exec(text);
  if (!window || !limit) return null;
  const [windowSeconds, capacity] = [Number(window[1]), Number(limit[1])];
  return windowSeconds <= MAX_WINDOW_SECONDS && Number.isSafeInteger(capacity)
    ? { windowSeconds, capacity, label: '', algorithm: limit[2] as RateAlgorithm }
    : null;
}

function isValue(name: string, text: string): boolean {
  if (name === 'state') return text === 'on' || text === 'off';
  if (name === 'name') return isReadable(text, 200);
  return readLimit(name, text === NO_LIMIT ? '1.TOKEN_BUCKET' : text) !== null;
}

/**
 * Reads exactly the form that the MCP server writes and refuses every other, so that nothing in an
 * address can be overlooked. The check value covers the case that a part got lost on the way.
 */
export function readPreparedChange(
  kind: PreparedKind,
  address: Iterable<[string, string]>
): PreparedChange | null {
  const parts = [...address];
  const names = parts.map(([name]) => name);
  const [last, check] = parts.pop() ?? [];
  if (last !== 'check' || check !== checkValue(kind, parts)) return null;
  if (new Set(names).size < names.length) return null;

  const next = (name: string) => (parts[0]?.[0] === name ? parts.shift()![1] : undefined);
  const ruleId = next('rule');
  const ruleSetId = next('set');
  if (!ruleId || !RULE_ID.test(ruleId) || !isReadable(ruleSetId, 128)) return null;

  if (kind === 'new') {
    const name = next('name');
    const scope = next('scope') as RuleScope;
    const state = next('state') ?? '';
    const keyStrategyId = KEY_STRATEGIES[scope];
    const bands = parts.map(([limit, text]) => readLimit(limit, text));
    const complete =
      bands.length > 0 && bands.length <= MAX_LIMITS && bands.every((band) => band !== null);
    if (!isReadable(name, 200) || !keyStrategyId || !isValue('state', state) || !complete) {
      return null;
    }
    const rule: Rule = {
      id: ruleId,
      name,
      enabled: state === 'on',
      scope,
      keyStrategyId,
      onLimitExceedPolicy: 'REJECT_REQUEST',
      bands,
      ruleSetId,
      tags: [],
      attributes: {},
      version: 0,
    };
    return { kind, rule };
  }

  const version = next('version') ?? '';
  if (!/^(0|[1-9][0-9]{0,15})$/.test(version) || parts.length === 0) return null;
  const changes: Part[] = [];
  while (parts.length > 0) {
    const [name, wanted] = parts.shift()!;
    const stored = next(STORED + name);
    // The stored name is only compared, so it may hold anything.
    if (stored === undefined || !(name === 'name' || isValue(name, stored))) return null;
    if (wanted === stored || !isValue(name, wanted)) return null;
    changes.push({ name, wanted, stored });
  }
  // Among many harmless limits nobody would notice the one that goes away.
  if (changes.filter(({ name }) => LIMIT_NAME.test(name)).length > 2 * MAX_LIMITS) return null;
  return { kind, ruleId, ruleSetId, version: Number(version), parts: changes };
}

/** What a part of an address would say about a rule as it is stored now. */
function valueOf(rule: Rule, name: string): string {
  if (name === 'state') return rule.enabled ? 'on' : 'off';
  if (name === 'name') return rule.name;
  const limits = rule.bands.filter((band) => name === `limit.${band.windowSeconds}`);
  return limits.map((band) => `${band.capacity}.${band.algorithm}`).join() || NO_LIMIT;
}

function changed(rule: Rule, parts: Part[]): Rule {
  const wanted = new Map(parts.map((part) => [part.name, part.wanted]));
  const kept = rule.bands.flatMap((band) => {
    const name = `limit.${band.windowSeconds}`;
    const text = wanted.get(name);
    if (text === undefined) return [band];
    const limit = readLimit(name, text);
    return limit ? [{ ...band, capacity: limit.capacity, algorithm: limit.algorithm }] : [];
  });
  const added = parts.flatMap((part) =>
    part.stored === NO_LIMIT ? (readLimit(part.name, part.wanted) ?? []) : []
  );
  return {
    ...rule,
    name: wanted.get('name') ?? rule.name,
    enabled: (wanted.get('state') ?? valueOf(rule, 'state')) === 'on',
    bands: [...kept, ...added],
  };
}

/**
 * A browser rounds large numbers, so the console never saves a rule that holds one of them. It
 * sends no attributes of a stored rule, so those may hold anything.
 */
function isExact(rule: Rule): boolean {
  try {
    assertSafeRuleNumbers({ ...rule, attributes: {} });
    return true;
  } catch {
    return false;
  }
}

/** Puts a prepared change beside the rules as they are stored now. */
export function openPreparedChange(change: PreparedChange | null, rules: Rule[]): OpenedChange {
  if (!change) return { state: 'invalid' };
  const find = (id: string, ruleSetId: string | null) =>
    rules.find((rule) => rule.id === id && rule.ruleSetId === ruleSetId);

  if (change.kind === 'new') {
    const { rule } = change;
    const stored = find(rule.id, rule.ruleSetId);
    if (!stored) return { state: 'ready', rule: null, data: rule };
    const names = ['state', 'name', ...rule.bands.map((band) => `limit.${band.windowSeconds}`)];
    const same =
      stored.scope === rule.scope &&
      stored.bands.length === rule.bands.length &&
      names.every((name) => valueOf(stored, name) === valueOf(rule, name));
    return { state: same ? 'saved' : 'exists' };
  }

  const stored = find(change.ruleId, change.ruleSetId);
  if (!stored) return { state: 'missing' };
  if (change.parts.every((part) => valueOf(stored, part.name) === part.wanted)) {
    return { state: 'saved' };
  }
  // The version alone would not notice a rule that was deleted and created again.
  if (
    stored.version !== change.version ||
    change.parts.some((part) => valueOf(stored, part.name) !== part.stored)
  ) {
    return { state: 'outdated' };
  }
  if (!isExact(stored)) return { state: 'inexact' };
  const data = changed(stored, change.parts);
  return data.bands.length > 0 ? { state: 'ready', rule: stored, data } : { state: 'invalid' };
}
