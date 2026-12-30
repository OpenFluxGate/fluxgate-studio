import { unstable_doesMiddlewareMatch as runsFor } from 'next/experimental/testing/server';
import { type MiddlewareConfig, type NextFetchEvent, NextRequest } from 'next/server';
import { encode } from 'next-auth/jwt';

import { afterEach, beforeEach, expect, it, vi } from 'vitest';

import { movedAddress } from '@/lib/movedAddress';

import middleware, { config } from './middleware';

const SECRET = 'only-for-this-test';
const session = (secret: string) => encode({ secret, token: { sub: 'somebody' } });
const open = (host: string, path: string, cookies: Record<string, string> = {}) =>
  middleware(
    new NextRequest(`http://${host}${path}`, {
      headers: {
        host,
        cookie: Object.entries(cookies)
          .map((cookie) => cookie.join('='))
          .join('; '),
      },
    }),
    {} as NextFetchEvent
  );
const removed = (response: Awaited<ReturnType<typeof open>>) =>
  (response?.headers.getSetCookie() ?? [])
    .filter((cookie) => cookie.includes('Expires=Thu, 01 Jan 1970'))
    .map((cookie) => cookie.split('=')[0]);

beforeEach(() => {
  vi.stubEnv('NEXTAUTH_SECRET', SECRET);
  vi.stubEnv('NEXTAUTH_URL', 'http://studio.localhost:3000');
});
afterEach(() => vi.unstubAllEnvs());

it.each([
  ['localhost:3000', 'http://studio.localhost:3000', 'http://studio.localhost:3000'],
  ['localhost:3000', 'http://studio.localhost:3000/', 'http://studio.localhost:3000'],
  ['localhost', 'http://studio.localhost', 'http://studio.localhost'],
  ['studio.localhost:3000', 'http://studio.localhost:3000', null],
  ['localhost:3000', 'http://localhost:3000', null],
  // Behind a proxy the server may see localhost although the browser is at the right address.
  ['localhost:3000', 'https://studio.example.com', null],
  ['localhost:3000', 'https://studio.localhost', null],
  ['localhost:3000', 'http://studio.localhost', null],
  ['127.0.0.1:3000', 'http://studio.localhost:3000', null],
  ['localhost:3000', undefined, null],
  ['localhost:3000', 'studio.localhost:3000', null],
  [null, 'http://studio.localhost:3000', null],
])('sends %s with the address %s to %s', (host, address, target) =>
  expect(movedAddress(host, address)).toBe(target)
);

it('leads from the old address to the same page and removes the old session', async () => {
  const token = await session(SECRET);
  const response = await open('localhost:3000', '/rules?refresh=off', {
    'next-auth.session-token.0': token.slice(0, 40),
    'next-auth.session-token.1': token.slice(40),
    'next-auth.csrf-token': 'kept',
  });
  expect(response?.status).toBe(307);
  expect(response?.headers.get('location')).toBe('http://studio.localhost:3000/rules?refresh=off');
  expect(removed(response)).toEqual(['next-auth.session-token.0', 'next-auth.session-token.1']);
});

it('leaves the session of another program at localhost alone', async () => {
  const other = await session('the secret of another program');
  const response = await open('localhost:3000', '/login', { 'next-auth.session-token': other });
  expect(response?.headers.get('location')).toBe('http://studio.localhost:3000/login');
  expect(removed(response)).toEqual([]);
});

it('leads a page that is still open at the old address to the new one', async () => {
  const signedIn = { 'next-auth.session-token': await session(SECRET) };
  const call = await open('localhost:3000', '/api/proxy/api/me', signedIn);
  expect(call?.status).toBe(401);
  expect(removed(call)).toEqual(['next-auth.session-token']);
  // Without this answer NextAuth would store the session at the old address again.
  const kept = await open('localhost:3000', '/api/auth/session', signedIn);
  expect(await kept?.json()).toEqual({});
  expect(removed(kept)).toEqual(['next-auth.session-token']);
  const button = await open('localhost:3000', '/api/auth/signin/keycloak');
  expect(await button?.json()).toEqual({ url: 'http://studio.localhost:3000/login' });
});

it('lets calls pass at an address that did not move', async () => {
  vi.stubEnv('NEXTAUTH_URL', 'http://localhost:3000');
  for (const path of ['/api/proxy/api/me', '/api/auth/session', '/api/auth/signin/keycloak']) {
    const response = await open('localhost:3000', path);
    expect(response?.headers.get('x-middleware-next')).toBe('1');
    expect(removed(response)).toEqual([]);
  }
});

it.each([
  ['localhost:3000', '/login', true],
  ['localhost:3000', '/', true],
  ['localhost:3000', '/rules', true],
  ['localhost:3000', '/api/proxy/api/me', true],
  ['localhost:3000', '/api/auth/session', true],
  ['localhost:3000', '/api/auth/signin/keycloak', true],
  ['localhost:3000', '/api/auth/signout', false],
  ['localhost:3000', '/api/auth/callback/keycloak', false],
  ['localhost:3000', '/brand/logo', false],
  ['localhost:3000', '/_next/static/a.js', false],
  ['studio.example.com', '/rules', true],
  ['studio.example.com', '/api/proxy/api/me', false],
  ['studio.example.com', '/api/auth/session', false],
])('is asked for %s%s: %s', (host, url, asked) =>
  expect(runsFor({ config: config as MiddlewareConfig, url, headers: { host } })).toBe(asked)
);

it('asks for a sign in at the right address only', async () => {
  const response = await open('studio.localhost:3000', '/rules');
  expect(response?.headers.get('location')).toContain('/login?callbackUrl=%2Frules');
  expect(await open('studio.localhost:3000', '/login')).toBeUndefined();
  const token = await session(SECRET);
  const signedIn = { 'next-auth.session-token': token };
  expect(await open('studio.localhost:3000', '/rules', signedIn)).toBeUndefined();
});
