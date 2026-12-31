/**
 * A key lookup stays behind, because opening its address looks the key up again, and the next
 * person to sign in may be another one.
 */
function withoutLookup(pathname: string, rest: string): string {
  return pathname === '/keys' ? pathname : pathname + rest;
}

/** The page to open again when a session ends while it is shown. */
export function openedPage({ pathname, search }: Pick<Location, 'pathname' | 'search'>): string {
  return withoutLookup(pathname, search);
}

/**
 * Where to go after the sign in. Only pages of this console count, so that no link can lead
 * somebody through the sign in to another site.
 */
export function returnPath(next: unknown, origin: string): string {
  if (typeof next !== 'string') return '/';
  let url: URL;
  try {
    url = new URL(next, origin);
  } catch {
    return '/';
  }
  const path = withoutLookup(url.pathname, url.search + url.hash);
  const page =
    url.origin === origin && !path.startsWith('//') && !url.pathname.startsWith('/login');
  return page ? path : '/';
}
