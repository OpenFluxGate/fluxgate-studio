import { expect, it } from 'vitest';

import { ApiError } from './api';
import { saveError } from './saveError';

const conflict = new ApiError(409, 'Conflict');
const tooLarge = (place?: string) =>
  new ApiError(
    400,
    'token bucket too large',
    place ? [`${place}: too large`] : [],
    'TOKEN_BUCKET_TOO_LARGE'
  );
const small = { windowSeconds: 60, capacity: 1, algorithm: 'TOKEN_BUCKET' };
const large = { windowSeconds: 86400, capacity: 200000, algorithm: 'TOKEN_BUCKET' };

it('tells a rule that changed apart from an id that is taken', () => {
  expect(saveError(conflict, [], 'en')).toContain('Someone else changed this rule first');
  expect(saveError(conflict, [], 'en', true)).toContain('already has a rule with this ID');
});

it('says in the language of the console why the server took nothing', () => {
  const reason = (status: number) => saveError(new ApiError(status, 'in English'), [], 'ko');
  expect(reason(401)).toBe('로그인이 만료되었습니다. 다시 로그인하세요.');
  expect(reason(403)).toBe('규칙을 바꿀 권한이 없습니다. 저장하지 않았습니다.');
  expect(reason(503)).toContain('서버가 응답하지 못했습니다');
  const tooLong = new DOMException('The operation timed out.', 'TimeoutError');
  const halfway = new DOMException('The user aborted a request.', 'AbortError');
  for (const away of [new TypeError('Failed to fetch'), tooLong, halfway]) {
    expect(saveError(away, [], 'ko')).toContain('서버에 연결하지 못했습니다');
  }
});

it('names the rule and the limit that the Admin API refused', () => {
  const rule = { id: 'daily', ruleSetId: 'login', bands: [small, large] };
  expect(saveError(tooLarge('bands[1].capacity'), [rule], 'en')).toMatch(
    /^Nothing was saved\. login \/ daily: .*104,249/
  );
  expect(saveError(tooLarge('bands[1].capacity'), [{ ...rule, ruleSetId: null }], 'ko')).toMatch(
    /^저장하지 않았습니다\. daily: .*104,249/
  );
});

it('takes the rule of an import from its position, not from its own arithmetic', () => {
  // The first rule is off, so the Admin API stores it although its limit is too large.
  const sent = [
    { id: 'daily', ruleSetId: 'a', bands: [large], enabled: false },
    { id: 'daily', ruleSetId: 'b', bands: [small, { ...large, windowSeconds: 3600 }] },
  ];
  expect(saveError(tooLarge('rules[1].bands[1].capacity'), sent, 'en')).toMatch(
    /b \/ daily: .* per 1 h/
  );
});

it('repeats every message that it cannot explain', () => {
  expect(saveError(tooLarge(), [{ id: 'daily', bands: [large] }], 'en')).toBe(
    'token bucket too large'
  );
  expect(saveError(tooLarge('rules[3].bands[0].capacity'), [], 'en')).toBe(
    'token bucket too large'
  );
  expect(saveError(new ApiError(400, 'name is required'), [], 'ko')).toBe('name is required');
  expect(saveError('odd', [], 'ko')).toBe('odd');
});
