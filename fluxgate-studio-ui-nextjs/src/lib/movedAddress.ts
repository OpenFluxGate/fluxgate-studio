/**
 * Browsers send the cookies of localhost to every program that waits there, whatever its port. A
 * console that got a name of its own, such as studio.localhost, still answers at localhost, where
 * nobody can sign in any more. Gives the new address for a request to the old one.
 */
export function movedAddress(host: string | null, address: string | undefined): string | null {
  if (!host || !address || !URL.canParse(address)) return null;
  const { protocol, hostname, port, origin } = new URL(address);
  const old = port ? `localhost:${port}` : 'localhost';
  return protocol === 'http:' && hostname.endsWith('.localhost') && host === old ? origin : null;
}
