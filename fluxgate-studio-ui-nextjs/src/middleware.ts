import { type NextFetchEvent, type NextRequest, NextResponse } from 'next/server';
import { getToken } from 'next-auth/jwt';
import { type NextRequestWithAuth, withAuth } from 'next-auth/middleware';

import { movedAddress } from '@/lib/movedAddress';

const SESSION_COOKIE = 'next-auth.session-token';

const requireSignIn = withAuth({
  pages: {
    signIn: '/login',
  },
});

/** A page that was open during the move still calls the old address. Its next step leads away. */
function leadTo(address: string, { pathname, search }: NextRequest['nextUrl']): NextResponse {
  if (pathname.startsWith('/api/proxy/')) {
    const message = 'Session expired. Please sign in again.';
    return NextResponse.json({ status: 401, message }, { status: 401 });
  }
  if (pathname.startsWith('/api/auth/signin/')) {
    return NextResponse.json({ url: `${address}/login` });
  }
  if (pathname === '/api/auth/session') return NextResponse.json({});
  return NextResponse.redirect(new URL(pathname + search, address));
}

export default async function middleware(request: NextRequest, event: NextFetchEvent) {
  const address = movedAddress(request.headers.get('host'), process.env.NEXTAUTH_URL);
  if (!address) {
    // Calls answer a missing session themselves.
    return request.nextUrl.pathname.startsWith('/api/')
      ? NextResponse.next()
      : requireSignIn(request as NextRequestWithAuth, event);
  }

  const response = leadTo(address, request.nextUrl);
  // Other programs at localhost may use the same cookie name, so only a session of Studio is removed.
  if (await getToken({ req: request })) {
    for (const { name } of request.cookies.getAll()) {
      if (name.startsWith(SESSION_COOKIE)) response.cookies.delete(name);
    }
  }
  return response;
}

export const config = {
  // Protect all routes except login, api/auth, the BFF proxy (which answers 401 as JSON itself),
  // the public branding images, static files, and public assets.
  // The login page and the calls are listed for the move to the new address only.
  matcher: [
    '/((?!login|brand|api/auth|api/proxy|_next/static|_next/image|favicon.ico|logo.svg|.*\\.png$|.*\\.jpg$|.*\\.jpeg$|.*\\.gif$|.*\\.svg$|.*\\.ico$).*)',
    '/login',
    { source: '/api/proxy/:path+', has: [{ type: 'host', value: 'localhost' }] },
    { source: '/api/auth/signin/:path+', has: [{ type: 'host', value: 'localhost' }] },
    { source: '/api/auth/session', has: [{ type: 'host', value: 'localhost' }] },
  ],
};
