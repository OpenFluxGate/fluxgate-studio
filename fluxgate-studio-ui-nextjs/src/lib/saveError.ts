import { ApiError, type CreateRuleRequest } from './api';
import { type Locale, translate } from './i18n';
import { TOKEN_BUCKET_TOO_LARGE, tokenBucketAdvice } from './tokenBucket';

type SentRule = Pick<CreateRuleRequest, 'id'> & {
  bands?: CreateRuleRequest['bands'];
  ruleSetId?: string | null;
};

/** The place of the refused limit in the request. Only an import has a position for the rule. */
const LIMIT = /^(?:rules\[(\d+)\]\.)?bands\[(\d+)\]/;

/** Says why nothing was saved. The rules have to stand in the order in which they were sent. */
export function saveError(
  error: unknown,
  sent: SentRule[],
  locale: Locale,
  isNew: boolean = false
): string {
  if (error instanceof ApiError) {
    if (error.status === 401) return translate(locale, 'error.session');
    if (error.status === 403) return translate(locale, 'rules.notAllowed');
    if (error.status === 409) return translate(locale, isNew ? 'rules.idTaken' : 'rules.conflict');
    if (error.status >= 500) return translate(locale, 'error.server');
  }
  // The browser answers with one of these when the server is away or takes too long. An answer that
  // had begun already is aborted.
  if (
    error instanceof TypeError ||
    (error instanceof Error && ['TimeoutError', 'AbortError'].includes(error.name))
  ) {
    return translate(locale, 'error.network');
  }
  if (error instanceof ApiError && error.code === TOKEN_BUCKET_TOO_LARGE) {
    const [, position, limit] = LIMIT.exec(error.details[0] ?? '') ?? [];
    const rule = sent[Number(position ?? 0)];
    const refused = rule?.bands?.[Number(limit)];
    if (refused) {
      const name = [rule.ruleSetId, rule.id].filter(Boolean).join(' / ');
      return `${translate(locale, 'rules.notSaved')} ${name}: ${tokenBucketAdvice(refused, locale)}`;
    }
  }
  return error instanceof Error ? error.message : String(error);
}
