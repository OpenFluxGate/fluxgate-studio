import { readFileSync } from 'node:fs';
import path from 'node:path';
import { describe, expect, it } from 'vitest';

import { type RateBand, type Rule } from '@/modules/admin/types';

import {
  checkValue,
  openPreparedChange,
  type PreparedKind,
  readPreparedChange,
  readPreparedChanges,
} from './preparedChange';

/** What the tests of the MCP server expect of its tools. Both programs have to agree on it. */
const GOLDEN = path.resolve(
  import.meta.dirname,
  '../../../fluxgate-studio-mcp/src/test/resources/golden'
);

interface Shape {
  name: string;
  state: string;
  scope: Rule['scope'];
  limits: Pick<RateBand, 'windowSeconds' | 'capacity' | 'algorithm'>[];
}

function golden(name: string): { before: Shape; after: Shape; reviewUrl: string } {
  return JSON.parse(readFileSync(path.join(GOLDEN, `fluxgate_prepare_${name}.json`), 'utf8'));
}

const shape = (rule: Rule): Shape => ({
  name: rule.name,
  state: rule.enabled ? 'on' : 'off',
  scope: rule.scope,
  limits: rule.bands.map(({ windowSeconds, capacity, algorithm }) => ({
    windowSeconds,
    capacity,
    algorithm,
  })),
});

const rule: Rule = {
  id: 'login-per-ip',
  name: 'Login',
  enabled: true,
  scope: 'PER_IP',
  keyStrategyId: 'ip',
  onLimitExceedPolicy: 'WAIT_FOR_REFILL',
  bands: [
    { windowSeconds: 60, capacity: 10, label: 'burst', algorithm: 'SLIDING_WINDOW' },
    { windowSeconds: 3600, capacity: 200, label: '', algorithm: 'TOKEN_BUCKET' },
  ],
  ruleSetId: 'login-api',
  tags: ['a, b'],
  attributes: { owner: 'team' },
  version: 4,
};

/** Adds the check value, so that a test meets the rule it is about and not the check. */
function checked(kind: PreparedKind, query: string): [string, string][] {
  const parts = [...new URLSearchParams(query)];
  return [...parts, ['check', checkValue(kind, parts)]];
}
const open = (kind: PreparedKind, query: string, rules = [rule]) =>
  openPreparedChange(readPreparedChange(kind, checked(kind, query)), rules);

const RULE = 'rule=login-per-ip&set=login-api&version=4';
const LIMIT = 'limit.60=20.SLIDING_WINDOW&was.limit.60=10.SLIDING_WINDOW';
const NEW =
  'rule=signup&set=login-api&name=Sign%20up&scope=PER_USER&state=on&limit.60=5.TOKEN_BUCKET';

describe('the setting of the console', () => {
  const signIn = 'https://studio.example.com';

  it.each([undefined, '', '  '])('is off with %j', (value) => {
    expect(readPreparedChanges(value, signIn)).toBe('off');
  });

  it.each([signIn, `${signIn}/`, ` ${signIn} `, 'HTTPS://Studio.example.com:443'])(
    'is on with %j',
    (value) => expect(readPreparedChanges(value, signIn)).toBe('on')
  );

  it.each([
    'studio.example.com',
    'http://studio.example.com',
    'https://studio.example.com:8443',
    'https://other.example.com',
    'https://studio.example.com/studio',
    'https://studio.example.com/?a=1',
    'https://user@studio.example.com',
    'javascript:alert(1)',
  ])('is wrong with %j', (value) => expect(readPreparedChanges(value, signIn)).toBe('wrong'));

  it('needs no address of the sign in', () => {
    expect(readPreparedChanges(signIn, undefined)).toBe('on');
    expect(readPreparedChanges(signIn, `${signIn}/api/auth`)).toBe('on');
  });
});

describe('an address of the MCP server', () => {
  it.each(['limits', 'everything', 'odd-text'])('gives the change %s', (name) => {
    const { before, after, reviewUrl } = golden(`rule_change.${name}`);
    const { pathname, searchParams } = new URL(reviewUrl);
    const stored: Rule = {
      ...rule,
      id: searchParams.get('rule')!,
      ruleSetId: searchParams.get('set'),
      version: Number(searchParams.get('version')),
      // The MCP server shows a name cleaned and shortened and compares the stored one.
      name: searchParams.get('was.name') ?? before.name,
      enabled: before.state === 'on',
      scope: before.scope,
      bands: before.limits.map((limit) => ({ ...limit, label: 'kept' })),
    };
    expect(pathname).toBe('/rules/change');
    const opened = openPreparedChange(readPreparedChange('change', searchParams), [stored]);
    expect(opened).toMatchObject({
      state: 'ready',
      rule: stored,
      data: { tags: rule.tags, attributes: rule.attributes, version: stored.version },
    });
    expect(opened.state === 'ready' && shape(opened.data)).toEqual(after);
  });

  it.each([
    ['plain', 'ip'],
    ['odd', 'global'],
  ])('gives the new rule %s', (name, keyStrategyId) => {
    const { after, reviewUrl } = golden(`new_rule.${name}`);
    const { pathname, searchParams } = new URL(reviewUrl);
    expect(pathname).toBe('/rules/new');
    const opened = openPreparedChange(readPreparedChange('new', searchParams), [rule]);
    expect(opened).toMatchObject({
      state: 'ready',
      rule: null,
      data: { keyStrategyId, onLimitExceedPolicy: 'REJECT_REQUEST', version: 0 },
    });
    expect(opened.state === 'ready' && shape(opened.data)).toEqual(after);
  });

  it('is refused when a part of it got lost or changed on the way', () => {
    const query = new URL(golden('rule_change.everything').reviewUrl).search;
    for (let end = 1; end < query.length; end++) {
      const cut = new URLSearchParams(query.slice(0, end));
      expect(readPreparedChange('change', cut), query.slice(0, end)).toBeNull();
      const other = `${query.slice(0, end)}~${query.slice(end + 1)}`;
      expect(readPreparedChange('change', new URLSearchParams(other)), other).toBeNull();
    }
    expect(readPreparedChange('change', new URLSearchParams(query))).not.toBeNull();
    expect(readPreparedChange('new', new URLSearchParams(query)), 'the other page').toBeNull();
  });
});

describe('a change of a stored rule', () => {
  it('leaves everything alone that it does not name', () => {
    expect(open('change', `${RULE}&${LIMIT}`)).toEqual({
      state: 'ready',
      rule,
      data: { ...rule, bands: [{ ...rule.bands[0], capacity: 20 }, rule.bands[1]] },
    });
  });

  it('switches, renames, adds and removes', () => {
    const query =
      `${RULE}&state=off&was.state=on&name=none&was.name=Login` +
      '&limit.1=2.FIXED_WINDOW&was.limit.1=none&limit.3600=none&was.limit.3600=200.TOKEN_BUCKET';
    expect(open('change', query)).toMatchObject({
      data: {
        name: 'none',
        enabled: false,
        bands: [
          rule.bands[0],
          { windowSeconds: 1, capacity: 2, label: '', algorithm: 'FIXED_WINDOW' },
        ],
      },
    });
    // A name that reads like the sign for no limit is still a name.
    expect(open('change', `${RULE}&name=x&was.name=none`, [{ ...rule, name: 'none' }])).toEqual({
      state: 'ready',
      rule: { ...rule, name: 'none' },
      data: { ...rule, name: 'x' },
    });
  });

  it('cannot be saved once the rule is another one', () => {
    const query = `${RULE}&${LIMIT}`;
    const minute = (limit: Partial<RateBand>) => ({
      ...rule,
      bands: [{ ...rule.bands[0], ...limit }, rule.bands[1]],
    });
    expect(open('change', query, [])).toEqual({ state: 'missing' });
    expect(open('change', query, [{ ...rule, ruleSetId: 'other' }])).toEqual({ state: 'missing' });
    for (const other of [
      { ...rule, version: 5 },
      minute({ capacity: 11 }),
      minute({ algorithm: 'FIXED_WINDOW' }),
      { ...rule, bands: rule.bands.slice(1) },
      { ...rule, bands: [...rule.bands, { ...rule.bands[0], label: 'twice' }] },
    ]) {
      expect(open('change', query, [other]), JSON.stringify(other)).toEqual({ state: 'outdated' });
    }
  });

  it('is done when the stored rule has the values, whatever its version', () => {
    const saved = { ...rule, version: 5, bands: [{ ...rule.bands[0], capacity: 20 }] };
    expect(open('change', `${RULE}&${LIMIT}`, [saved])).toEqual({ state: 'saved' });
  });

  it.each([
    ['nothing changes', RULE],
    ['no version', 'rule=login-per-ip&set=login-api&state=off&was.state=on'],
    ['a version that is no number', `${RULE.replace('=4', '=four')}&${LIMIT}`],
    ['a version with a zero in front', `${RULE.replace('=4', '=04')}&${LIMIT}`],
    ['an odd rule id', `${RULE.replace('login-per-ip', 'a%2Fb')}&${LIMIT}`],
    ['no rule set', `rule=login-per-ip&version=4&${LIMIT}`],
    ['another order', `set=login-api&rule=login-per-ip&version=4&${LIMIT}`],
    ['no stored value', `${RULE}&limit.60=20.SLIDING_WINDOW`],
    ['the stored value of something else', `${RULE}&state=off&was.name=Login`],
    ['the same value twice', `${RULE}&state=on&was.state=on`],
    ['a part that comes twice', `${RULE}&state=off&was.state=on&state=off&was.state=on`],
    ['something unknown', `${RULE}&${LIMIT}&deniedKeys=x&was.deniedKeys=`],
    ['something behind the change', `${RULE}&${LIMIT}&kiosk=`],
    ['a state that is neither on nor off', `${RULE}&state=false&was.state=on`],
    ['a scope', `${RULE}&scope=GLOBAL&was.scope=PER_IP`],
    ['no requests', `${RULE}&limit.60=0.TOKEN_BUCKET&was.limit.60=10.SLIDING_WINDOW`],
    ['a fraction', `${RULE}&limit.60=1.5.TOKEN_BUCKET&was.limit.60=10.SLIDING_WINDOW`],
    ['no algorithm', `${RULE}&limit.60=20&was.limit.60=10.SLIDING_WINDOW`],
    ['an unknown algorithm', `${RULE}&limit.60=20.LEAKY&was.limit.60=10.SLIDING_WINDOW`],
    ['a window of nothing', `${RULE}&limit.0=20.TOKEN_BUCKET&was.limit.0=none`],
    ['a window that is no number', `${RULE}&limit.1e2=20.TOKEN_BUCKET&was.limit.1e2=none`],
    // Services overflow with a window of that length and then refuse every request.
    [
      'a window of more than 366 days',
      `${RULE}&limit.31622401=20.FIXED_WINDOW&was.limit.31622401=none`,
    ],
    ['a longer stored window', `${RULE}&limit.31622401=none&was.limit.31622401=20.FIXED_WINDOW`],
    [
      'a number that a browser rounds',
      `${RULE}&limit.9=9007199254740993.TOKEN_BUCKET&was.limit.9=none`,
    ],
    ['an empty name', `${RULE}&name=&was.name=Login`],
    ['a name with a space behind it', `${RULE}&name=New%20&was.name=Login`],
    ['a name with a no break space behind it', `${RULE}&name=New%C2%A0&was.name=Login`],
    ['a name that is too long', `${RULE}&name=${'a'.repeat(201)}&was.name=Login`],
  ])('is refused with %s', (_, query) => {
    expect(readPreparedChange('change', checked('change', query))).toBeNull();
  });

  it('holds no more limits than the MCP server writes', () => {
    const limits = (count: number) =>
      Array.from(
        { length: count },
        (_, index) => `&limit.${index + 1}=9.TOKEN_BUCKET&was.limit.${index + 1}=none`
      ).join('');
    expect(readPreparedChange('change', checked('change', RULE + limits(20)))).not.toBeNull();
    expect(readPreparedChange('change', checked('change', RULE + limits(21)))).toBeNull();
    const more = (count: number) => limits(count).replace(/&was[^&]*/g, '');
    const one = NEW.replace('&limit.60=5.TOKEN_BUCKET', '');
    expect(readPreparedChange('new', checked('new', one + more(10)))).not.toBeNull();
    expect(readPreparedChange('new', checked('new', one + more(11)))).toBeNull();
  });

  it('is not offered for a rule whose numbers a browser rounds', () => {
    const [first, second] = rule.bands;
    const large = { ...rule, bands: [first, { ...second, capacity: 2 ** 60 }] };
    expect(open('change', `${RULE}&${LIMIT}`, [large])).toEqual({ state: 'inexact' });
    const attributes = { ...rule, attributes: { account: 1234567890123456789 } };
    expect(open('change', `${RULE}&${LIMIT}`, [attributes])).toMatchObject({ state: 'ready' });
  });

  it('is refused when it takes the last limit away', () => {
    const query =
      `${RULE}&limit.60=none&was.limit.60=10.SLIDING_WINDOW` +
      '&limit.3600=none&was.limit.3600=200.TOKEN_BUCKET';
    expect(open('change', query)).toEqual({ state: 'invalid' });
  });
});

describe('a new rule', () => {
  it('gets the key that belongs to its scope', () => {
    expect(open('new', NEW)).toMatchObject({
      state: 'ready',
      rule: null,
      data: { id: 'signup', enabled: true, keyStrategyId: 'userId', bands: [{ capacity: 5 }] },
    });
  });

  it('does not replace a stored rule', () => {
    const taken = { ...rule, id: 'signup' };
    expect(open('new', NEW, [taken])).toEqual({ state: 'exists' });
    expect(open('new', NEW, [{ ...taken, ruleSetId: 'other' }])).toMatchObject({ state: 'ready' });
    const opened = open('new', NEW);
    const saved = opened.state === 'ready' ? { ...opened.data, version: 7 } : rule;
    expect(open('new', NEW, [saved])).toEqual({ state: 'saved' });
    for (const other of [
      { ...saved, enabled: false },
      { ...saved, name: 'Other' },
      { ...saved, scope: 'PER_IP' as const },
      { ...saved, bands: [...saved.bands, ...rule.bands.slice(1)] },
    ]) {
      expect(open('new', NEW, [other]), JSON.stringify(other)).toEqual({ state: 'exists' });
    }
  });

  it.each([
    ['no name', NEW.replace('&name=Sign%20up', '')],
    ['the custom scope', NEW.replace('PER_USER', 'CUSTOM')],
    ['no state', NEW.replace('&state=on', '')],
    ['no limit', NEW.replace('&limit.60=5.TOKEN_BUCKET', '')],
    ['a window of more than 366 days', `${NEW}&limit.31622401=20.FIXED_WINDOW`],
    ['a limit that is taken away', NEW.replace('5.TOKEN_BUCKET', 'none')],
    ['a stored value', `${NEW}&was.limit.60=1.TOKEN_BUCKET`],
    ['something unknown', `${NEW}&tags=a`],
  ])('is refused with %s', (_, query) => {
    expect(readPreparedChange('new', checked('new', query))).toBeNull();
  });
});

describe('a name', () => {
  const read = (name: string) => {
    const parts: [string, string][] = [
      ...new URLSearchParams(RULE),
      ['name', name],
      ['was.name', 'old'],
    ];
    return readPreparedChange('change', [...parts, ['check', checkValue('change', parts)]]);
  };

  // Both lists are the ones of the tests of the MCP server.
  it.each([
    '\uacb0\uc81c API \uc81c\ud55c',
    '\u1100\u1167\u11af\u110c\u1166',
    '\u6c7a\u6e08\u3000\u304b\u3099',
    '\u0627\u0644\u0652\u0639\u064e\u0631\u064e\u0628',
    '\u0645\u06cc\u200c\u062e\u0648\u0627\u0647\u0645',
    '\u0939\u093f\u0928\u094d\u0926\u0940',
    '\u0930\u093e\u091c\u094d\u200d\u092f',
    '\u0dc1\u0dca\u200d\u0dbb\u0dd3',
    '\u2764\ufe0f 1\ufe0f\u20e3 \ud83d\udc4d\ud83c\udffd',
    '\ud83d\udc69\ud83c\udffd\u200d\ud83d\udcbb',
    '\u2764\ufe0f\u200d\ud83d\udd25',
    '\ud83c\uddf0\ud83c\uddf7 \ud83e\udee9',
  ])('may be %s', (name) => expect(read(name)).not.toBeNull());

  it.each([
    'rule-1\u200d2',
    'rule-1\u200c2',
    'rule-1\ufe0f',
    'rule-1\ufe0f2',
    'rule#\ufe0e1',
    'rule\u200d-1',
    'rule-1\u20e3\ufe0f',
    '\u2764\ufe0f\ufe0f',
    '\ud83d\udc4d\u200d',
    '\ud83d\udc4d\u200c\ud83d\udc4d',
    '\ud83d\udc4d\u200d1',
    '1\u200d\ud83d\udc4d',
    '\u0915\u200d\u0645',
    '\uacb0\u200d\uc81c',
    'a\u202eb',
    'a\u200bb',
    'a\u00adb',
    'a\u3164b',
    'a\nb',
    'a\u0000b',
    'a\u2028b',
    'a\ud83c\udff4\udb40\udc67b',
    'a\ufdd0b',
  ])('may not hide a character: %j', (name) => expect(read(name)).toBeNull());
});
