import { type RateBand, type Rule } from '@/modules/admin/types';

import { formatCount } from './format';
import { type Locale, translate } from './i18n';
import { algorithmLabel, fieldLabel, limitDetails, valueLabel } from './labels';
import { formatLimit, formatPeriod } from './ruleMeaning';

export interface FieldChange {
  field: string;
  label: string;
  before: string;
  after: string;
}

const FIELDS = [
  'name',
  'enabled',
  'scope',
  'keyStrategyId',
  'onLimitExceedPolicy',
  'bands',
  'ruleSetId',
  'tags',
] as const;

const isEmpty = (value: unknown) =>
  value === undefined || value === null || value === '' || (Array.isArray(value) && !value.length);

/** A page shows no spaces at the ends of a text and only one of several in a row. */
const asSeen = (text: string) => text.replace(/\s+/g, ' ').trim();

/**
 * Writes both values out as they are stored when they differ but look the same on a page. That
 * happens with spaces, and one tag with a comma reads like two tags.
 */
function legible(row: FieldChange, before: unknown, after: unknown): FieldChange {
  const stored = [JSON.stringify(before), JSON.stringify(after)];
  return (row.before || row.after) &&
    asSeen(row.before) === asSeen(row.after) &&
    stored[0] !== stored[1]
    ? { ...row, before: stored[0], after: stored[1] }
    : row;
}

function fieldRow(field: string, before: unknown, after: unknown, locale: Locale): FieldChange {
  const show = (value: unknown) => (isEmpty(value) ? '' : valueLabel(field, value, locale));
  const row = { field, label: fieldLabel(field, locale), before: show(before), after: show(after) };
  return legible(row, before, after);
}

/** Puts each stored limit beside what becomes of it. One with the same name goes first. */
export function pairLimits(before: RateBand[], after: RateBand[]): [RateBand?, RateBand?][] {
  const rest = [...after];
  const take = (stored: RateBand, sameName: boolean) => {
    const index = rest.findIndex(
      (band) =>
        band.windowSeconds === stored.windowSeconds && (!sameName || band.label === stored.label)
    );
    return index < 0 ? undefined : rest.splice(index, 1)[0];
  };
  const named = before.map((stored) => take(stored, true));
  const pairs: [RateBand?, RateBand?][] = [
    ...before.map((stored, index): [RateBand, RateBand?] => [
      stored,
      named[index] ?? take(stored, false),
    ]),
    ...rest.map((added): [undefined, RateBand] => [undefined, added]),
  ];
  const seconds = ([stored, next]: [RateBand?, RateBand?]) => (stored ?? next)!.windowSeconds;
  return pairs.sort((a, b) => seconds(a) - seconds(b));
}

/** How many times as large a number gets, so that a digit too much catches the eye. */
function factor(before: number, after: number, locale: Locale): string {
  const digits = { maximumSignificantDigits: after < before ? 2 : 3 };
  const times = (after / before).toLocaleString('en-US', digits);
  return times === '1' ? '' : ` (${translate(locale, 'confirm.factor', { times })})`;
}

function limitRows(before: RateBand[], after: RateBand[], locale: Locale): FieldChange[] {
  const requests = (band: RateBand) =>
    translate(locale, 'confirm.requests', { count: formatCount(band.capacity) });
  const whole = (band?: RateBand) => (band ? requests(band) + limitDetails(band, locale) : '');
  return pairLimits(before, after).flatMap(([stored, next]) => {
    const window = formatPeriod((stored ?? next)!.windowSeconds, locale);
    // A number that stays gets no row of its own, so the name of the limit holds it.
    const limit =
      stored && stored.capacity === next?.capacity
        ? formatLimit(stored, locale)
        : translate(locale, 'confirm.limit', { window });
    const row = (label: string, show: (band: RateBand) => string) => {
      const [before, after] = [show(stored!), show(next!)];
      return legible({ field: 'bands', label, before, after }, before, after);
    };
    return stored && next
      ? [
          {
            field: 'bands',
            label: limit,
            before: requests(stored),
            after: requests(next) + factor(stored.capacity, next.capacity, locale),
          },
          row(`${limit} · ${translate(locale, 'form.algorithm')}`, (band) =>
            algorithmLabel(band.algorithm, locale)
          ),
          row(`${limit} · ${fieldLabel('name', locale)}`, (band) => band.label),
        ]
      : [{ field: 'bands', label: limit, before: whole(stored), after: whole(next) }];
  });
}

/** One row for each thing that changes, so that nobody has to compare two long texts. */
export function diffRules(
  before: Rule | null,
  after: Partial<Rule>,
  locale: Locale = 'en'
): FieldChange[] {
  return FIELDS.flatMap((field) =>
    field === 'bands'
      ? limitRows(before?.bands ?? [], after.bands ?? [], locale)
      : [fieldRow(field, before?.[field], after[field], locale)]
  ).filter((change) => change.before !== change.after);
}
