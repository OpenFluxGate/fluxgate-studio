import { formatCount } from './format';
import { type Locale, translate } from './i18n';
import { formatPeriod } from './ruleMeaning';

interface Limit {
  windowSeconds: number;
  capacity: number;
  algorithm?: string;
}

/** The Admin API uses this name for the refusal and for the problem of a stored rule. */
export const TOKEN_BUCKET_TOO_LARGE = 'TOKEN_BUCKET_TOO_LARGE';

/** Services with Redis count a token bucket up to two to the power of 53 microseconds. */
const CAPACITY_TIMES_SECONDS = 9_007_199_254;
/** By default Redis forgets every count but the one of a fixed window after so long a silence. */
export const FORGOTTEN_AFTER_SECONDS = 604_800;

export function largestTokenBucket(windowSeconds: number): number {
  return Math.floor(CAPACITY_TIMES_SECONDS / windowSeconds);
}

export function exceedsTokenBucket(limit: Limit): boolean {
  return (
    (limit.algorithm || 'TOKEN_BUCKET') === 'TOKEN_BUCKET' &&
    limit.windowSeconds >= 1 &&
    limit.capacity > largestTokenBucket(limit.windowSeconds)
  );
}

/** Says how large a token bucket may be and what else counts such a limit. */
export function tokenBucketAdvice(limit: Limit, locale: Locale): string {
  return translate(
    locale,
    limit.windowSeconds > FORGOTTEN_AFTER_SECONDS ? 'limit.tooLargeLong' : 'limit.tooLarge',
    {
      window: formatPeriod(limit.windowSeconds, locale),
      max: formatCount(largestTokenBucket(limit.windowSeconds)),
    }
  );
}
