import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { ruleIdentity } from '@/modules/admin/types';

import {
  type ApiRule,
  AUDIT_FAILED_EVENT,
  createRule,
  type CreateRuleRequest,
  exportRules,
  fetchAudit,
  fetchPrivateTopRejected,
  fetchRuleSetStatus,
  fetchTimeseries,
  fetchTopRejected,
  importRules,
  lookupKey,
  ruleUrl,
  toggleRule,
  updateRule,
} from './api';
import { mapApiRuleToRule, mapRuleToUpdateRequest } from './mappers';

describe('scoped rule identities', () => {
  it('encodes both parts without merging separator characters', () => {
    const url = new URL(ruleUrl('shared /?', 'set &=/', '/toggle'), 'http://localhost');
    expect(url.pathname).toBe('/api/proxy/api/rules/shared%20%2F%3F/toggle');
    expect(url.searchParams.get('ruleSetId')).toBe('set &=/');
    expect(url.searchParams.has('unassigned')).toBe(false);
    expect(ruleIdentity({ id: 'b/c', ruleSetId: 'a' })).not.toBe(
      ruleIdentity({ id: 'c', ruleSetId: 'a/b' })
    );
  });
  it('distinguishes legacy, default and explicit unassigned selectors', () => {
    expect(ruleUrl('shared')).toBe('/api/proxy/api/rules/shared');
    expect(ruleUrl('shared', null)).toBe('/api/proxy/api/rules/shared?unassigned=true');
    expect(ruleUrl('shared', 'default')).toBe('/api/proxy/api/rules/shared?ruleSetId=default');
    expect(ruleIdentity({ id: 'shared', ruleSetId: null })).not.toBe(
      ruleIdentity({ id: 'shared', ruleSetId: 'default' })
    );
  });
  it('refuses empty assigned selectors', () => {
    expect(() => ruleUrl('shared', '')).toThrow('must not be empty');
    expect(() => ruleUrl('shared', ' ')).toThrow('must not be empty');
  });
});

const rule: CreateRuleRequest = {
  id: 'numeric-rule',
  name: 'Numeric rule',
  enabled: true,
  scope: 'GLOBAL',
  keyStrategyId: 'global',
  onLimitExceedPolicy: 'REJECT_REQUEST',
  bands: [{ windowSeconds: 60, capacity: 100, label: 'minute' }],
  attributes: { vendor: { counter: 12, ratio: 0.25, opaque: '9223372036854775807' } },
};
const fetchMock = vi.fn();
beforeEach(() => {
  fetchMock.mockReset();
  fetchMock.mockImplementation(async () => Response.json({}));
  vi.stubGlobal('fetch', fetchMock);
});
afterEach(() => vi.unstubAllGlobals());

describe('lossless export and numeric write boundaries', () => {
  it('exports the original JSON bytes including nested BSON int64 values', async () => {
    const original =
      '[{"id":"numeric-rule","attributes":{"nested":[9223372036854775807,-9223372036854775808]},"version":9007199254740993}]';
    fetchMock.mockResolvedValue(
      new Response(original, { headers: { 'Content-Type': 'application/json' } })
    );
    expect(await exportRules()).toBe(original);
  });
  it('rejects unsafe nested numbers parsed from an export before import sends anything', async () => {
    const parsed = JSON.parse(
      '[{"id":"numeric-rule","attributes":{"nested":[9223372036854775807]}}]'
    );
    await expect(importRules(parsed)).rejects.toThrow(/safe integer/);
    expect(fetchMock).not.toHaveBeenCalled();
  });
  it.each([
    { ...rule, bands: [{ windowSeconds: 9007199254740992, capacity: 100 }] },
    { ...rule, bands: [{ windowSeconds: 60, capacity: 9007199254740992 }] },
    { ...rule, bands: [{ windowSeconds: 1.5, capacity: 100 }] },
    { ...rule, attributes: { extension: [{ counter: -9007199254740992 }] } },
    { ...rule, attributes: { extension: Infinity } },
  ])('rejects unsafe create payload before the network request', async (payload) => {
    await expect(createRule(payload)).rejects.toThrow(/safe integer|finite/);
    expect(fetchMock).not.toHaveBeenCalled();
  });
  it('rejects unsafe optimistic version before setting If-Match or sending a body', async () => {
    await expect(updateRule(rule.id, { ...rule, version: 9007199254740992 })).rejects.toThrow(
      /safe integer/
    );
    expect(fetchMock).not.toHaveBeenCalled();
  });
  it('preserves safe nested extension fields and integer strings on import and edit', async () => {
    await importRules([rule]);
    expect(JSON.parse(fetchMock.mock.calls[0][1].body).rules[0]).toEqual(rule);
    await updateRule(rule.id, { ...rule, version: Number.MAX_SAFE_INTEGER });
    expect(JSON.parse(fetchMock.mock.calls[1][1].body)).toEqual({
      ...rule,
      version: Number.MAX_SAFE_INTEGER,
    });
    expect(new Headers(fetchMock.mock.calls[1][1].headers).get('If-Match')).toBe(
      String(Number.MAX_SAFE_INTEGER)
    );
  });
  it('keeps the band algorithm on import and through the console edit mapping', async () => {
    const sliding = {
      ...rule,
      bands: [{ windowSeconds: 60, capacity: 100, label: 'minute', algorithm: 'SLIDING_WINDOW' }],
    };
    await importRules([sliding]);
    expect(JSON.parse(fetchMock.mock.calls[0][1].body).rules[0].bands[0].algorithm).toBe(
      'SLIDING_WINDOW'
    );
    const fetched: ApiRule = { ...sliding, ruleSetId: 'set', tags: [], attributes: {}, version: 1 };
    const edited = mapApiRuleToRule(fetched);
    await updateRule(edited.id, mapRuleToUpdateRequest(edited), edited.ruleSetId);
    expect(JSON.parse(fetchMock.mock.calls[1][1].body).bands[0].algorithm).toBe('SLIDING_WINDOW');
  });
});

describe('changes that came with an address', () => {
  const urls = () => fetchMock.mock.calls.map(([url]) => url);

  it('marks only these for the activity log', async () => {
    await createRule(rule);
    await createRule(rule, true);
    await updateRule(rule.id, { ...rule, version: 1 }, 'login api');
    await updateRule(rule.id, { ...rule, version: 1 }, 'login api', true);
    const stored = '/api/proxy/api/rules/numeric-rule?ruleSetId=login+api';
    expect(urls()).toEqual([
      '/api/proxy/api/rules',
      '/api/proxy/api/rules?prepared=true',
      stored,
      `${stored}&prepared=true`,
    ]);
  });

  it('asks what a rule set holds besides its rules', async () => {
    fetchMock.mockResolvedValue(Response.json({ published: true, deniedKeys: 3 }));
    expect(await fetchRuleSetStatus('login&api')).toEqual({ published: true, deniedKeys: 3 });
    expect(urls()).toEqual(['/api/proxy/api/rule-set-status?ruleSetId=login%26api']);
  });
});

describe('console API', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('announces an audit failure the Admin API reports', async () => {
    const target = new EventTarget();
    const listener = vi.fn();
    target.addEventListener(AUDIT_FAILED_EVENT, listener);
    vi.stubGlobal('window', target);
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response('{"id":"r1"}', {
          status: 200,
          headers: { 'content-type': 'application/json', 'x-studio-audit': 'failed' },
        })
      )
    );

    await toggleRule('r1', 'set', 4);

    expect(listener).toHaveBeenCalledTimes(1);
  });

  it('switches only the rule that the person saw', async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response('{"id":"r1"}', { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await toggleRule('r1', 'set', 4);
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/proxy/api/rules/r1/toggle?ruleSetId=set');
    expect(init.method).toBe('PATCH');
    expect(new Headers(init.headers).get('If-Match')).toBe('4');
  });

  it('sends key lookups in the request body, never in the URL', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response('{"key":"u1"}', {
        status: 200,
        headers: { 'content-type': 'application/json' },
      })
    );
    vi.stubGlobal('fetch', fetchMock);

    await lookupKey({ value: '123456789', transform: 'none', window: '24h' });

    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/proxy/api/keys/decisions');
    expect(url).not.toContain('123456789');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({
      value: '123456789',
      transform: 'none',
      window: '24h',
    });
  });

  it('uses the private rejected key endpoint for Overview', async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response('[]', { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await fetchPrivateTopRejected({ window: '24h' }, 5, 'checkout api');
    expect(fetchMock.mock.calls[0][0]).toBe(
      '/api/proxy/api/monitoring/top-rejected-private?window=24h&limit=5&ruleSetId=checkout+api'
    );
  });

  it('builds monitoring query strings', async () => {
    const fetchMock = vi
      .fn()
      .mockImplementation(
        async () =>
          new Response('[]', { status: 200, headers: { 'content-type': 'application/json' } })
      );
    vi.stubGlobal('fetch', fetchMock);

    await fetchTopRejected({ window: '24h' }, 5, 'checkout api');
    await fetchAudit({ action: 'RULE_UPDATE', q: 'r1', page: 2, size: 50 });

    expect(fetchMock.mock.calls[0][0]).toBe(
      '/api/proxy/api/monitoring/top-rejected?window=24h&limit=5&ruleSetId=checkout+api'
    );
    expect(fetchMock.mock.calls[1][0]).toBe(
      '/api/proxy/api/audit?page=2&size=50&action=RULE_UPDATE&q=r1'
    );

    await fetchTimeseries({ from: '1', to: '2' }, 'a');
    expect(fetchMock.mock.calls[2][0]).toBe(
      '/api/proxy/api/monitoring/timeseries?from=1&to=2&ruleSetId=a'
    );
  });
});

describe('read-only decision event client', () => {
  it('uses only the restricted event GET with no-store and propagates errors', async () => {
    const { fetchDecisionEvents } = await import('./api');
    fetchMock.mockResolvedValueOnce(Response.json({ items: [], nextCursor: null }));
    expect(await fetchDecisionEvents({ from: 1, to: 1000 })).toEqual({
      items: [],
      nextCursor: null,
    });
    expect(fetchMock).toHaveBeenCalledWith('/api/proxy/api/events?from=1&to=1000&limit=50', {
      cache: 'no-store',
    });
    fetchMock.mockResolvedValueOnce(Response.json({ message: 'Denied' }, { status: 403 }));
    await expect(fetchDecisionEvents({ from: 1, to: 1000 })).rejects.toThrow();
  });
});
