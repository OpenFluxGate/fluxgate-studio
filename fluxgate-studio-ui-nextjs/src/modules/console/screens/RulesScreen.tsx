'use client';

import React, { useMemo, useRef, useState } from 'react';
import { useRouter } from 'next/navigation';

import { Download, Eye, Pencil, Play, Plus, Trash2, Upload } from 'lucide-react';
import useSWR from 'swr';

import {
  ApiError,
  assertSafeRuleNumbers,
  createRule,
  type CreateRuleRequest,
  deleteRule,
  exportRules,
  fetchOverview,
  fetchRules,
  importRules,
  toggleRule,
  updateRule,
} from '@/lib/api';
import { changeWarnings, type RuleChange } from '@/lib/changeReview';
import { formatCount } from '@/lib/format';
import { type Locale, type MessageKey } from '@/lib/i18n';
import { algorithmLabel, scopeLabel, valueLabel } from '@/lib/labels';
import { mapApiRuleToRule, mapRuleToCreateRequest, mapRuleToUpdateRequest } from '@/lib/mappers';
import { type PreparedKind } from '@/lib/preparedChange';
import { diffRules, type FieldChange } from '@/lib/ruleDiff';
import { describeBand, formatLimit } from '@/lib/ruleMeaning';
import { saveError } from '@/lib/saveError';
import { windowLabel } from '@/lib/timeRange';
import { exceedsTokenBucket, TOKEN_BUCKET_TOO_LARGE, tokenBucketAdvice } from '@/lib/tokenBucket';
import { RuleFormPanel, SimulationPanel } from '@/modules/admin';
import { type FieldErrors, type RateBand, type Rule, ruleIdentity } from '@/modules/admin/types';

import { ConfirmChangeDialog } from '../ConfirmChangeDialog';
import { Field } from '../controls';
import { useI18n } from '../I18nProvider';
import { useMe } from '../MeProvider';
import { PreparedChangeReview, useRuleSetStatus } from '../PreparedChange';
import { RuleProblems } from '../RuleProblems';
import { RangeMenu } from '../TimeRangePicker';
import {
  Badge,
  BUTTON,
  BUTTON_PRIMARY,
  IconButton,
  INPUT,
  Notice,
  PageHeader,
  PageIntro,
  Panel,
  TD,
  TH,
} from '../ui';
import { useLive } from '../useLive';

type Wanted = RuleChange['after'] & Partial<Rule>;

type Pending =
  | { kind: 'save'; rule: Rule | null; data: Wanted; changes: FieldChange[] }
  | { kind: 'toggle'; rule: Rule; changes: FieldChange[] }
  | { kind: 'delete'; rule: Rule; changes: FieldChange[] };

function toFieldErrors(details: string[]): FieldErrors {
  const errors: FieldErrors = {};
  for (const detail of details) {
    const separator = detail.indexOf(':');
    if (separator > 0) {
      errors[detail.slice(0, separator).trim()] = detail.slice(separator + 1).trim();
    }
  }
  return errors;
}

function tooLargeErrors(bands: RateBand[], locale: Locale): FieldErrors {
  return Object.fromEntries(
    bands.flatMap((band, index) =>
      exceedsTokenBucket(band)
        ? [[`bands[${index}].capacity`, tokenBucketAdvice(band, locale)]]
        : []
    )
  );
}

// Somebody waits for this answer to save a change.
const READ_AGAIN_MILLIS = 15_000;

const loadRules = async (signal?: AbortSignal) =>
  (await fetchRules(undefined, signal)).map(mapApiRuleToRule);

/** Creates a rule, or replaces the stored one that was read when the change began. */
async function saveRule(stored: Rule | null, wanted: Wanted, prepared: boolean) {
  if (stored) {
    // The Admin API keeps the attributes that a request leaves out. A browser would turn a date or
    // a long number in them into something else.
    const request = { ...mapRuleToUpdateRequest(wanted), attributes: {} };
    await updateRule(wanted.id, request, stored.ruleSetId, prepared);
  } else {
    await createRule(mapRuleToCreateRequest(wanted), prepared);
  }
}

const COUNT_WINDOWS = ['1h', '6h', '24h'] as const;
type CountWindow = (typeof COUNT_WINDOWS)[number];

/** The list of the rules. Two other addresses open it with a change that is ready to review. */
export function RulesScreen({ prepared }: { prepared?: PreparedKind }) {
  const { t, locale } = useI18n();
  const { isAdmin } = useMe();
  const router = useRouter();
  const rules = useSWR('rules', () => loadRules());
  const [countWindow, setCountWindow] = useState<CountWindow>('24h');
  const daily = useLive(`overview:${countWindow}`, () => fetchOverview({ window: countWindow }));

  const [query, setQuery] = useState('');
  const [editing, setEditing] = useState<Rule | null | undefined>(undefined);
  const [draft, setDraft] = useState<Rule>();
  const [simulating, setSimulating] = useState<Rule | null>(null);
  const [pending, setPending] = useState<Pending | null>(null);
  const [busy, setBusy] = useState(false);
  const [formErrors, setFormErrors] = useState<FieldErrors>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const importInput = useRef<HTMLInputElement>(null);

  const rejectedBySet = useMemo(
    () => new Map((daily.data?.ruleSets ?? []).map((set) => [set.ruleSetId, set.rejected])),
    [daily.data]
  );

  const matches = useMemo(() => {
    const needle = query.trim().toLowerCase();
    return (rules.data ?? []).filter(
      (rule) =>
        !needle ||
        rule.id.toLowerCase().includes(needle) ||
        rule.name.toLowerCase().includes(needle) ||
        (rule.ruleSetId ?? '').toLowerCase().includes(needle) ||
        rule.tags.some((tag) => tag.toLowerCase().includes(needle))
    );
  }, [rules.data, query]);

  const groups = useMemo(() => {
    const byGroup = new Map<string | null, Rule[]>();
    for (const rule of matches) {
      byGroup.set(rule.ruleSetId, [...(byGroup.get(rule.ruleSetId) ?? []), rule]);
    }
    return [...byGroup.entries()].sort(([a], [b]) =>
      a === null ? 1 : b === null ? -1 : a.localeCompare(b)
    );
  }, [matches]);

  const pendingChange: RuleChange | null =
    pending?.kind === 'save'
      ? { before: pending.rule, after: pending.data }
      : pending?.kind === 'toggle'
        ? { before: pending.rule, after: { ...pending.rule, enabled: !pending.rule.enabled } }
        : null;
  const { status, asking } = useRuleSetStatus(pendingChange);
  // The answer of an earlier dialog can be out of date.
  const ruleSetStatus = asking ? undefined : status;

  const confirmPending = async () => {
    if (!pending) return;
    setBusy(true);
    setError(null);
    setFormError(null);
    try {
      if (pending.kind === 'toggle') {
        await toggleRule(pending.rule.id, pending.rule.ruleSetId, pending.rule.version);
      } else if (pending.kind === 'delete') {
        await deleteRule(pending.rule.id, pending.rule.ruleSetId);
      } else {
        await saveRule(pending.rule, pending.data, Boolean(draft));
      }
      setPending(null);
      closeEditor();
      await rules.mutate();
    } catch (err) {
      setPending(null);
      // The list has to show what the other person made of the rule.
      if (err instanceof ApiError && err.status === 409) void rules.mutate();
      if (pending.kind === 'save' && editing !== undefined) {
        if (err instanceof ApiError && err.code === TOKEN_BUCKET_TOO_LARGE) {
          setFormErrors(tooLargeErrors(pending.data.bands ?? [], locale));
        } else if (err instanceof ApiError && err.details.length > 0) {
          setFormErrors(toFieldErrors(err.details));
        }
        setFormError(saveError(err, [pending.data], locale, !pending.rule));
      } else {
        setError(saveError(err, [pending.kind === 'save' ? pending.data : pending.rule], locale));
      }
    } finally {
      setBusy(false);
    }
  };

  const openEditor = (rule: Rule | null, values?: Rule) => {
    setFormErrors({});
    setFormError(null);
    setDraft(values);
    setEditing(rule);
  };

  const closeEditor = () => {
    setEditing(undefined);
    setFormErrors({});
    setFormError(null);
    // The values of the address were taken over or given up, so it has nothing more to show.
    if (draft) router.replace('/rules');
  };

  /** Saves the change of an address as it stands there. Returns why it was refused. */
  const savePrepared = async (stored: Rule | null, wanted: Rule) => {
    try {
      await saveRule(stored, wanted, true);
      return null;
    } catch (err) {
      return saveError(err, [wanted], locale, !stored);
    } finally {
      // An answer that got lost says nothing about the rule. The list does.
      void rules.mutate();
    }
  };

  const onSave = (form: Wanted) => {
    const before = editing ?? null;
    // The Admin API puts a new rule without a rule set into this one.
    const data = before || form.ruleSetId ? form : { ...form, ruleSetId: 'default' };
    setFormErrors({});
    setFormError(null);
    setPending({ kind: 'save', rule: before, data, changes: diffRules(before, data, locale) });
  };

  const onExport = async () => {
    try {
      const blob = new Blob([await exportRules()], { type: 'application/json' });
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = `fluxgate-rules-${new Date().toISOString().slice(0, 10)}.json`;
      document.body.appendChild(link);
      link.click();
      link.remove();
      URL.revokeObjectURL(url);
    } catch (err) {
      setError(saveError(err, [], locale));
    }
  };

  const onImport = async (event: React.ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    setError(null);
    setNotice(null);
    let payload: CreateRuleRequest[] = [];
    try {
      const parsed = JSON.parse(await file.text());
      payload = Array.isArray(parsed) ? parsed : parsed?.rules;
      if (!Array.isArray(payload) || payload.length === 0) {
        setError(t('rules.importInvalid'));
        return;
      }
      payload.forEach(assertSafeRuleNumbers);
      if (!window.confirm(t('rules.importConfirm', { count: payload.length, file: file.name }))) {
        return;
      }
      const result = await importRules(payload);
      setNotice(t('rules.imported', { ...result }));
      await rules.mutate();
    } catch (err) {
      setError(
        err instanceof SyntaxError ? t('rules.importNotJson') : saveError(err, payload, locale)
      );
    }
  };

  const pendingTitle = (item: Pending) =>
    item.kind === 'save' && !item.rule
      ? t('rules.confirmNew', { id: item.data.id })
      : `${(item.kind === 'save' ? item.rule : item.rule)?.ruleSetId ?? t('rules.unassigned')} / ${item.kind === 'save' ? item.data.id : item.rule.id}`;

  return (
    <div>
      <PageHeader heading={false} title={t('rules.title')}>
        <RangeMenu
          label={t('rules.countWindow')}
          value={countWindow}
          options={COUNT_WINDOWS}
          format={(option) => windowLabel(option, locale)}
          onChange={setCountWindow}
        />
        <button type="button" className={BUTTON} onClick={onExport}>
          <Download size={14} aria-hidden />
          {t('rules.export')}
        </button>
        {isAdmin ? (
          <>
            <button type="button" className={BUTTON} onClick={() => importInput.current?.click()}>
              <Upload size={14} aria-hidden />
              {t('rules.import')}
            </button>
            <input
              ref={importInput}
              type="file"
              accept="application/json"
              hidden
              aria-hidden
              tabIndex={-1}
              onChange={onImport}
            />
            <button type="button" className={BUTTON_PRIMARY} onClick={() => openEditor(null)}>
              <Plus size={14} aria-hidden />
              {t('rules.new')}
            </button>
          </>
        ) : (
          <Badge icon={Eye}>{t('rules.readOnly')}</Badge>
        )}
      </PageHeader>
      <PageIntro title={t('rules.title')}>{t('rules.intro')}</PageIntro>
      <form
        role="search"
        className="border-line bg-panel mb-4 flex flex-wrap items-end gap-3 rounded-md border p-3"
        onSubmit={(event) => event.preventDefault()}
      >
        <Field id="rule-search" label={t('rules.searchLabel')} className="min-w-0 flex-1 basis-56">
          <input
            id="rule-search"
            name="q"
            type="search"
            autoComplete="off"
            spellCheck={false}
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            placeholder={`${t('rules.search')}…`}
            className={`${INPUT} w-full`}
          />
        </Field>
        {query && (
          <button className={BUTTON} type="button" onClick={() => setQuery('')}>
            {t('rules.clearSearch')}
          </button>
        )}
        {rules.data && (
          <span role="status" className="text-muted self-center text-xs">
            {t('rules.matches', { count: matches.length, total: rules.data.length })}
          </span>
        )}
      </form>

      {prepared && (
        <PreparedChangeReview
          kind={prepared}
          rules={rules.data}
          hidden={editing !== undefined || draft !== undefined}
          traffic={{
            window: windowLabel(countWindow, locale),
            data: daily.data,
            error: daily.error,
          }}
          readRules={() => loadRules(AbortSignal.timeout(READ_AGAIN_MILLIS))}
          showRules={(read) => void rules.mutate(read, { revalidate: false })}
          save={savePrepared}
          onEdit={openEditor}
        />
      )}
      {error && (
        <Notice tone="bad" onClose={() => setError(null)} reveal>
          {error}
        </Notice>
      )}
      {daily.error && (
        <Notice tone="warn">
          {t('rules.countFailed')}{' '}
          <button type="button" className="underline" onClick={() => void daily.mutate()}>
            {t('common.retry')}
          </button>
        </Notice>
      )}
      {notice && <Notice onClose={() => setNotice(null)}>{notice}</Notice>}
      <RuleProblems
        rules={rules.data ?? []}
        actions={
          isAdmin
            ? {
                saveAgain: (rule) => setPending({ kind: 'save', rule, data: rule, changes: [] }),
                edit: openEditor,
              }
            : undefined
        }
      />

      <Panel
        title={t('rules.listTitle')}
        state={{
          loading: !rules.data && !rules.error,
          error: rules.data ? undefined : rules.error,
          staleError: rules.data ? rules.error : undefined,
          onRetry: () => void rules.mutate(),
        }}
        data={{
          headers: [
            t('col.ruleSet'),
            t('col.rule'),
            t('col.scope'),
            t('col.limit'),
            t('col.meaning'),
            t('col.enabled'),
          ],
          rows: matches.map((rule) => [
            rule.ruleSetId,
            rule.id,
            scopeLabel(rule.scope, locale),
            valueLabel('bands', rule.bands, locale),
            rule.bands.map((band) => describeBand(band, locale)).join(' / '),
            t(rule.enabled ? 'rules.status.on' : 'rules.status.off'),
          ]),
        }}
        csvName="rules.csv"
      >
        <div
          role="region"
          aria-label={t('rules.listTitle')}
          tabIndex={0}
          className="overflow-x-auto"
        >
          <table className="w-full text-[13px]">
            <thead>
              <tr>
                <th scope="col" className={TH}>
                  {t('col.rule')}
                </th>
                <th scope="col" className={TH}>
                  {t('col.scope')}
                </th>
                <th scope="col" className={TH}>
                  {t('col.limit')}
                </th>
                <th scope="col" className={TH}>
                  {t('col.meaning')}
                </th>
                <th scope="col" className={TH}>
                  {t('col.enabled')}
                </th>
                <th scope="col" className={`${TH} text-right`}>
                  {t('rules.actions')}
                </th>
              </tr>
            </thead>
            <tbody>
              {groups.map(([ruleSetId, members]) => (
                <React.Fragment key={ruleSetId ?? '__none__'}>
                  <tr>
                    <th
                      scope="colgroup"
                      colSpan={6}
                      className="border-line bg-panel2 border-b px-3 py-1.5 text-left text-[13px] font-semibold"
                    >
                      <span className="mono">{ruleSetId ?? t('rules.unassigned')}</span>
                      {ruleSetId && (
                        <span className="num text-muted ml-3 text-xs font-normal">
                          {t('rules.rejectedIn', {
                            window: t(`window.${countWindow}` as MessageKey),
                            count:
                              !daily.error && rejectedBySet.has(ruleSetId)
                                ? formatCount(rejectedBySet.get(ruleSetId)!)
                                : '–',
                          })}
                        </span>
                      )}
                    </th>
                  </tr>
                  {members.map((rule) => (
                    <tr key={ruleIdentity(rule)} className="hover:bg-panel2/60">
                      <td className={TD}>
                        <div className="mono text-fg whitespace-nowrap" translate="no">
                          {rule.id}
                        </div>
                        {rule.name !== rule.id && (
                          <div className="text-muted text-xs">{rule.name}</div>
                        )}
                      </td>
                      <td className={TD}>
                        <Badge>{scopeLabel(rule.scope, locale)}</Badge>
                      </td>
                      <td className={`${TD} num whitespace-nowrap`}>
                        {rule.bands.map((band) => (
                          <div key={band.windowSeconds}>
                            {formatLimit(band, locale)}
                            <span className="text-muted ml-1.5 text-xs">
                              {algorithmLabel(band.algorithm, locale)}
                            </span>
                          </div>
                        ))}
                      </td>
                      <td className={`${TD} text-fg2`}>
                        {rule.bands.map((band) => (
                          <div key={band.windowSeconds}>{describeBand(band, locale)}</div>
                        ))}
                      </td>
                      <td className={TD}>
                        {isAdmin ? (
                          <button
                            type="button"
                            role="switch"
                            aria-checked={rule.enabled}
                            aria-label={t('rules.toggleLabel', { id: rule.id })}
                            onClick={() =>
                              setPending({
                                kind: 'toggle',
                                rule,
                                changes: diffRules(
                                  rule,
                                  { ...rule, enabled: !rule.enabled },
                                  locale
                                ),
                              })
                            }
                            className="text-fg2 hover:text-fg flex h-8 items-center gap-2 rounded px-1 text-xs transition-colors"
                          >
                            <span
                              aria-hidden
                              className={`relative inline-block h-5 w-9 rounded-full transition-colors ${rule.enabled ? 'bg-primary' : 'bg-line-strong'}`}
                            >
                              <span
                                className={`absolute top-0.5 left-0 h-4 w-4 rounded-full bg-white shadow transition-transform ${rule.enabled ? 'translate-x-[18px]' : 'translate-x-0.5'}`}
                              />
                            </span>
                            <span className="whitespace-nowrap">
                              {t(rule.enabled ? 'rules.status.on' : 'rules.status.off')}
                            </span>
                          </button>
                        ) : (
                          <Badge tone={rule.enabled ? 'ok' : 'neutral'}>
                            {t(rule.enabled ? 'rules.status.on' : 'rules.status.off')}
                          </Badge>
                        )}
                      </td>
                      <td className={TD}>
                        <div className="flex justify-end gap-1">
                          <IconButton
                            label={t('rules.simulate')}
                            icon={Play}
                            onClick={() => setSimulating(rule)}
                            quiet
                          />
                          {isAdmin && (
                            <>
                              <IconButton
                                label={t('rules.edit')}
                                icon={Pencil}
                                onClick={() => openEditor(rule)}
                                quiet
                              />
                              <IconButton
                                label={t('rules.delete')}
                                icon={Trash2}
                                onClick={() => setPending({ kind: 'delete', rule, changes: [] })}
                                quiet
                                align="end"
                                className="hover:text-bad"
                              />
                            </>
                          )}
                        </div>
                      </td>
                    </tr>
                  ))}
                </React.Fragment>
              ))}
              {rules.data && groups.length === 0 && (
                <tr>
                  <td colSpan={6} className={`${TD} text-muted py-8 text-center`}>
                    {t('rules.empty')}
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </Panel>

      {editing !== undefined && (
        <RuleFormPanel
          rule={editing}
          draft={draft}
          serverErrors={formErrors}
          formError={formError}
          onClose={closeEditor}
          onSave={onSave}
        />
      )}
      {simulating && <SimulationPanel rule={simulating} onClose={() => setSimulating(null)} />}
      {pending && (
        <ConfirmChangeDialog
          title={pendingTitle(pending)}
          changes={pending.changes}
          busy={busy}
          confirmLabel={
            pending.kind === 'delete'
              ? t('rules.deleteConfirmLabel')
              : pending.kind === 'toggle'
                ? t(pending.rule.enabled ? 'rules.turnOff' : 'rules.turnOn')
                : undefined
          }
          note={
            pending.kind === 'save' && pending.changes.length === 0
              ? t('rules.saveUnchanged')
              : undefined
          }
          warnings={[
            ...(pendingChange
              ? changeWarnings(pendingChange, rules.data, ruleSetStatus, locale)
              : []),
            t(
              pending.kind === 'delete'
                ? 'rules.deleteWarning'
                : pending.kind === 'save'
                  ? 'rules.confirmWarning'
                  : pending.rule.enabled
                    ? 'rules.turnOffWarning'
                    : 'rules.turnOnWarning'
            ),
          ]}
          loading={pendingChange !== null && ruleSetStatus === undefined}
          onCancel={() => setPending(null)}
          onConfirm={confirmPending}
        />
      )}
    </div>
  );
}
