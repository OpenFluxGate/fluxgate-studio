import { formatCount } from './format';
import { type Locale, type MessageKey, translate } from './i18n';

interface BandLike {
  windowSeconds: number;
  capacity: number;
  algorithm?: string;
  quotaPeriod?: string | null;
}

const DAY = 86_400;

export function formatPeriod(seconds: number, locale: Locale): string {
  if (Number.isInteger(seconds)) {
    if (seconds >= 2 * DAY && seconds % DAY === 0) {
      return translate(locale, 'unit.days', { n: seconds / DAY });
    }
    if (seconds >= 3600 && seconds % 3600 === 0) {
      return translate(locale, 'unit.hour', { n: seconds / 3600 });
    }
    if (seconds >= 60 && seconds % 60 === 0) {
      return translate(locale, 'unit.minute', { n: seconds / 60 });
    }
    return translate(locale, 'unit.second', { n: seconds });
  }
  return translate(locale, 'meaning.about', {
    value: translate(locale, 'unit.second', { n: seconds.toFixed(1) }),
  });
}

export function describeBand(band: BandLike, locale: Locale): string {
  if (!(band.capacity > 0) || !(band.windowSeconds > 0)) {
    return '';
  }
  if (band.quotaPeriod) {
    const key = `quota.${band.quotaPeriod}` as MessageKey;
    const period = translate(locale, key);
    return translate(locale, 'meaning.calendar', {
      capacity: formatCount(band.capacity),
      period: period === key ? band.quotaPeriod : period,
    });
  }
  if (band.algorithm === 'SLIDING_WINDOW' || band.algorithm === 'FIXED_WINDOW') {
    return translate(
      locale,
      band.algorithm === 'SLIDING_WINDOW' ? 'meaning.sliding' : 'meaning.fixed',
      {
        capacity: formatCount(band.capacity),
        window: formatPeriod(band.windowSeconds, locale),
      }
    );
  }
  return translate(locale, 'meaning.burst', {
    capacity: formatCount(band.capacity),
    period: formatPeriod(band.windowSeconds / band.capacity, locale),
  });
}

export function formatLimit(band: BandLike, locale: Locale = 'en'): string {
  return translate(locale, 'limit.compact', {
    capacity: formatCount(band.capacity),
    window: formatPeriod(band.windowSeconds, locale),
  });
}
