import { expect, it } from 'vitest';

import { openedPage, returnPath } from './returnPath';

const ORIGIN = 'https://studio.example.com';

it.each([
  ['/events?window=1h&outcome=REJECT', '/events?window=1h&outcome=REJECT'],
  ['/audit?q=%ED%95%9C%EB%8F%84', '/audit?q=%ED%95%9C%EB%8F%84'],
  // After a failed sign in NextAuth passes the full address.
  [`${ORIGIN}/rules?refresh=off`, '/rules?refresh=off'],
  // The address of a lookup leads to the sign in when the session cookie is gone.
  ['/keys?value=alice&transform=none', '/keys'],
])('comes back to %s', (next, path) => expect(returnPath(next, ORIGIN)).toBe(path));

it.each([
  undefined,
  ['/rules', '/events'],
  '',
  '/',
  'https://evil.example/rules',
  'http://studio.example.com/rules',
  'https://studio.example.com.evil.example/',
  'https://studio.example.com@evil.example/',
  '//evil.example',
  '/\\evil.example',
  '\\\\evil.example',
  '/\t/evil.example',
  '/.//evil.example',
  'javascript:alert(1)',
  'https://',
  '/login?callbackUrl=%2Frules',
])('falls back to the first page for %j', (next) => expect(returnPath(next, ORIGIN)).toBe('/'));

it('keeps the filters of a page but not the key of a lookup', () => {
  expect(openedPage({ pathname: '/events', search: '?window=1h' })).toBe('/events?window=1h');
  expect(openedPage({ pathname: '/keys', search: '?value=alice&type=plain' })).toBe('/keys');
});
