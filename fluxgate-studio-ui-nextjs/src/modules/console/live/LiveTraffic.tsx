'use client';

import React, { useEffect, useMemo, useRef, useState } from 'react';

import {
  type ApiDecisionEvent,
  fetchDecisionEvents,
  fetchOverview,
  fetchRules,
  fetchTimeseries,
} from '@/lib/api';
import { formatBucket, formatPercent } from '@/lib/format';
import { type MessageKey } from '@/lib/i18n';
import {
  aggregateFeed,
  breaches,
  type LiveFeed,
  rateOf,
  ruleCapacities,
  topRuleSets,
} from '@/lib/liveFeed';
import { useTheme } from '@/modules/admin';

import { useI18n } from '../I18nProvider';
import { Panel, type PanelState } from '../ui';
import { useLive, useNow } from '../useLive';

import {
  arrowScales,
  type EngineLabels,
  groupsFor,
  LiveEngine,
  type Motion,
  type PanelKind,
  SAMPLE_LAG,
} from './engine';
import { useOnScreen, usePageVisible, useReducedMotion } from './motion';

import styles from './live.module.css';

export const LIVE_POLL = 5_000;
const SAMPLE_KEEP = 70_000;
const MOTIONS: Motion[] = ['off', 'calm', 'lively'];

// Samples are merged across polls, the event endpoint returns the newest page only.
const sampleBuffer = new Map<string, ApiDecisionEvent>();

async function fetchSamples(): Promise<ApiDecisionEvent[]> {
  const now = Date.now();
  const range = { from: now - SAMPLE_KEEP, to: now + 1 };
  const [all, rejected] = await Promise.all([
    fetchDecisionEvents({ ...range, limit: 100 }),
    fetchDecisionEvents({ ...range, limit: 50, outcome: 'REJECT' }),
  ]);
  for (const item of [...all.items, ...rejected.items]) sampleBuffer.set(item.id, item);
  for (const [id, item] of sampleBuffer) {
    if (item.occurredAt < now - SAMPLE_KEEP) sampleBuffer.delete(id);
  }
  return [...sampleBuffer.values()].sort((a, b) => a.occurredAt - b.occurredAt);
}

const fixed = (value: number) => value.toFixed(value < 10 ? 1 : 0);

function LiveCanvas({
  engine,
  kind,
  height,
  label,
}: {
  engine: LiveEngine;
  kind: PanelKind;
  height: number;
  label: string;
}) {
  const ref = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    const canvas = ref.current;
    if (!canvas) return;
    engine.attach(kind, canvas);
    const observer =
      typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(() => engine.resize(kind));
    observer?.observe(canvas);
    return () => {
      observer?.disconnect();
      engine.detach(kind);
    };
  }, [engine, kind]);
  return (
    <div className={styles.wrap} style={{ height }}>
      <canvas ref={ref} role="img" aria-label={label} data-live-canvas={kind} />
    </div>
  );
}

function Segment<T extends string>({
  label,
  value,
  options,
  onChange,
}: {
  label: string;
  value: T;
  options: { value: T; label: string; disabled?: boolean; title?: string }[];
  onChange: (value: T) => void;
}) {
  return (
    <div className={styles.segment} role="group" aria-label={label}>
      {options.map((option) => (
        <button
          key={option.value}
          type="button"
          aria-pressed={option.value === value}
          disabled={option.disabled}
          title={option.title}
          onClick={() => onChange(option.value)}
        >
          {option.label}
        </button>
      ))}
    </div>
  );
}

export function LiveTraffic({
  motion,
  onMotion,
  canSample,
  canReadRules,
}: {
  motion: Motion;
  onMotion: (motion: Motion) => void;
  /** The viewer may read the decision event sample. */
  canSample: boolean;
  /** The viewer may read rules, which give each sample its height. */
  canReadRules: boolean;
}) {
  const { t, locale } = useI18n();
  const { resolved } = useTheme();
  const now = useNow();

  const overview = useLive('live:overview', () => fetchOverview({ window: '5m' }), LIVE_POLL);
  const ruleSets = useMemo(() => topRuleSets(overview.data), [overview.data]);
  const series = useLive('live:series', () => fetchTimeseries({ window: '5m' }), LIVE_POLL);
  const bySet = useLive(
    ruleSets.length ? `live:sets:${ruleSets.join('\u0000')}` : null,
    () =>
      Promise.all(
        ruleSets.map(async (ruleSetId) => ({
          ruleSetId,
          series: await fetchTimeseries({ window: '5m' }, ruleSetId),
        }))
      ),
    LIVE_POLL
  );
  const events = useLive(canSample ? 'live:events' : null, fetchSamples, LIVE_POLL);
  const rules = useLive(
    canSample && canReadRules ? 'live:rules' : null,
    () => fetchRules(),
    60_000
  );

  const capacities = useMemo(() => ruleCapacities(rules.data ?? []), [rules.data]);
  const waitingForSets = ruleSets.length > 0 && !bySet.data;
  const feed: LiveFeed | null = useMemo(
    () =>
      waitingForSets
        ? null
        : aggregateFeed({
            total: series.data,
            bySet: bySet.data,
            ruleSets,
            events: canSample ? (events.data ?? []) : null,
            capacities,
            updatedAt: series.updatedAt ?? 0,
          }),
    [
      waitingForSets,
      series.data,
      bySet.data,
      ruleSets,
      canSample,
      events.data,
      capacities,
      series.updatedAt,
    ]
  );

  const labels: EngineLabels = useMemo(
    () => ({
      limiter: t('live.limiter'),
      clients: t('live.clients'),
      upstream: t('live.upstream'),
      allowedTraffic: t('live.allowedTraffic'),
      throughput: t('live.throughput'),
      rejectRate: t('live.rejectRate'),
      hottest: t('live.hottest'),
      perSecond: '/s',
      requestsPerSecond: t('live.reqPerSec'),
      used: t('live.used'),
      noValue: t('live.noSample'),
      others: t('live.others'),
      unassigned: t('live.unassigned'),
      limit: t('live.limit'),
      now: t('live.secondsAgo', { n: 0 }),
      secondsAgo: (n: number) => t('live.secondsAgo', { n }),
      ruleSets: (n: number) => t('live.ruleSets', { n }),
    }),
    [t]
  );
  const [engine] = useState(() => new LiveEngine(labels));
  const [focus, setFocus] = useState<string | null>(null);
  const [hover, setHover] = useState<string | null>(null);
  const [selection, setSelection] = useState<Set<string> | null>(null);
  const [rowRef, onScreen] = useOnScreen<HTMLElement>();
  const visible = usePageVisible();
  const reduced = useReducedMotion();
  const dark = resolved === 'dark';
  const running = motion !== 'off' && !reduced && visible && onScreen && !!feed;

  useEffect(() => () => engine.destroy(), [engine]);
  useEffect(() => {
    engine.listenSelection(setSelection);
    return () => engine.listenSelection(null);
  }, [engine]);
  useEffect(() => {
    engine.setLabels(labels);
    engine.setTheme(dark);
    engine.setMotion(motion);
    engine.setFeed(feed);
    engine.setHighlight(focus, hover);
    engine.redraw();
  }, [engine, labels, dark, motion, feed, focus, hover]);
  useEffect(() => engine.setRunning(running), [engine, running]);

  const groups = useMemo(() => groupsFor(feed, dark, labels), [feed, dark, labels]);
  const latest = feed?.windows[feed.windows.length - 1];
  const total = rateOf(latest);
  const hot = useMemo(() => breaches(feed), [feed]);
  const windowLabel = feed ? formatBucket(feed.windowMillis, locale) : '';
  const arrows = arrowScales(total, motion);

  const samples = feed?.samples ?? null;
  const play = now - SAMPLE_LAG;
  const shownSamples = useMemo(
    () => (samples ?? []).filter((sample) => sample.t <= play && sample.t > play - 60_000),
    [samples, play]
  );
  const noHeight = shownSamples.filter((sample) => sample.allowed && sample.ratio === null).length;
  const picked = selection ? shownSamples.filter((sample) => selection.has(sample.id)) : [];
  const pickedBySet = new Map<string, number>();
  for (const sample of picked) {
    pickedBySet.set(sample.ruleSetId, (pickedBySet.get(sample.ruleSetId) ?? 0) + 1);
  }

  const error = series.error ?? overview.error ?? bySet.error;
  const state: PanelState = {
    loading: !feed && !error,
    error: feed ? undefined : error,
    staleError: feed ? error : undefined,
    onRetry: () => {
      void overview.mutate();
      void series.mutate();
      void bySet.mutate();
    },
  };
  const modeText = running
    ? t('live.arrows', { allowed: arrows.allowed, rejected: arrows.rejected })
    : t('live.still');
  const first = hot[0];

  return (
    <section
      ref={rowRef}
      className="mb-4"
      aria-labelledby="row-live"
      data-live-running={running ? 'true' : 'false'}
    >
      <div className={styles.bar}>
        <h2 id="row-live" className="text-fg flex h-8 items-center text-sm font-semibold">
          {t('live.title')}
          <span className={styles.chip}>
            <i aria-hidden />
            {t('live.badge')}
          </span>
        </h2>
        <div className={styles.tools}>
          <span className={styles.label}>{t('live.groupBy')}</span>
          <Segment
            label={t('live.groupBy')}
            value="set"
            options={[
              { value: 'set', label: t('live.group.set') },
              {
                value: 'client',
                label: t('live.group.client'),
                disabled: true,
                title: t('live.clientLater'),
              },
            ]}
            onChange={() => undefined}
          />
          <span className={styles.label} title={t('live.motionHelp')}>
            {t('live.motion')}
          </span>
          <Segment
            label={t('live.motion')}
            value={motion}
            options={MOTIONS.map((value) => ({
              value,
              label: t(`live.motion.${value}` as MessageKey),
            }))}
            onChange={onMotion}
          />
        </div>
      </div>

      {first && (
        <div className={styles.alert} role="status" aria-live="polite">
          <span className={styles.alertDot} aria-hidden />
          <b>{t('live.breach')}</b>
          <span className="mono">{first.ruleSetId || t('live.unassigned')}</span>
          <span>
            {t('live.breachDetail', {
              n: first.rejected,
              window: windowLabel,
              pct: formatPercent(first.rate),
            })}
          </span>
          {hot.length > 1 && <span>{t('live.more', { n: hot.length - 1 })}</span>}
        </div>
      )}
      {first && <div className={styles.edge} aria-hidden />}

      <div className={styles.grid}>
        <Panel
          title={t('live.topology')}
          description={t('live.topologyHelp')}
          menu={false}
          className={`${styles.panel} ${styles.wide} ${first ? styles.breach : ''}`}
          bodyClassName={styles.body}
          state={state}
        >
          <LiveCanvas
            engine={engine}
            kind="topo"
            height={300}
            label={t('live.canvasTopology', {
              rate: fixed(total.allowed + total.rejected),
              rejected: fixed(total.rejected),
            })}
          />
          <div className={styles.foot}>
            <span>{t('live.window', { window: windowLabel })}</span>
            <span>{t('live.allowedRate', { n: fixed(total.allowed) })}</span>
            <span className={styles.rejected}>
              {t('live.rejectedRate', { n: fixed(total.rejected) })}
            </span>
            <span>
              <i className={styles.swatch} aria-hidden />
              {t('live.passed')}
            </span>
            <span>
              <i className={`${styles.swatch} ${styles.red}`} aria-hidden />
              {t('live.bounced')}
            </span>
            <span className={styles.mode}>{modeText}</span>
          </div>
        </Panel>

        <Panel
          title={t('live.xview')}
          description={t('live.xviewHelp')}
          menu={false}
          className={styles.panel}
          bodyClassName={styles.body}
          state={state}
        >
          {samples === null ? (
            <p className={styles.note}>{t('live.noSamples')}</p>
          ) : (
            <>
              <LiveCanvas
                engine={engine}
                kind="xview"
                height={300}
                label={t('live.canvasXview', {
                  n: shownSamples.length,
                  rejected: shownSamples.filter((sample) => !sample.allowed).length,
                })}
              />
              <div className={styles.foot}>
                <span>{t('live.sample', { n: shownSamples.length })}</span>
                <span className={styles.rejected}>{t('live.bottomBand')}</span>
                <span className={styles.mode}>{t('live.drag')}</span>
                {noHeight > 0 && <span>{t('live.noCapacity', { n: noHeight })}</span>}
                {picked.length > 0 && (
                  <span className={styles.selection}>
                    <span>
                      <b>{t('live.selected', { n: picked.length })}</b>
                    </span>
                    <span className={styles.rejected}>
                      {t('live.selectedRejected', {
                        n: picked.filter((sample) => !sample.allowed).length,
                      })}
                    </span>
                    <span className="mono">
                      {t('live.selectedTop', {
                        list: [...pickedBySet.entries()]
                          .sort((a, b) => b[1] - a[1])
                          .slice(0, 3)
                          .map(([id, n]) => `${id || t('live.unassigned')} ${n}`)
                          .join(', '),
                      })}
                    </span>
                  </span>
                )}
              </div>
            </>
          )}
        </Panel>

        <Panel
          title={t('live.gauges')}
          description={t('live.gaugesHelp')}
          menu={false}
          className={`${styles.panel} ${styles.wide}`}
          bodyClassName={styles.body}
          state={state}
        >
          <LiveCanvas
            engine={engine}
            kind="gauges"
            height={214}
            label={t('live.canvasGauges', {
              rate: fixed(total.allowed + total.rejected),
              pct: formatPercent(
                total.allowed + total.rejected
                  ? total.rejected / (total.allowed + total.rejected)
                  : 0
              ),
            })}
          />
          <div className={styles.foot}>
            <span>{t('live.window', { window: windowLabel })}</span>
            <span>{t('live.redline')}</span>
            <span className={styles.mode}>{modeText}</span>
          </div>
        </Panel>

        <Panel
          title={t('live.eq')}
          description={t('live.eqHelp')}
          menu={false}
          className={styles.panel}
          bodyClassName={styles.body}
          state={state}
        >
          <LiveCanvas
            engine={engine}
            kind="eq"
            height={214}
            label={t('live.canvasEq', {
              list: groups
                .map((group) => {
                  const rate = rateOf(latest, group.key);
                  return `${group.label} ${fixed(rate.allowed + rate.rejected)}`;
                })
                .join(', '),
            })}
          />
          <div className={styles.foot}>
            <span>{t('live.peak')}</span>
            <span className={styles.rejected}>{t('live.redCap')}</span>
          </div>
        </Panel>
      </div>

      {groups.length > 0 && (
        <div className={styles.legend} onMouseLeave={() => setHover(null)}>
          <span className={styles.legendTitle}>{t('live.legend')}</span>
          {groups.map((group) => {
            const rate = rateOf(latest, group.key);
            const count = latest?.sets[group.key];
            const isHot = hot.some((entry) => entry.ruleSetId === group.key);
            return (
              <button
                key={group.key}
                type="button"
                className={`${styles.item} ${isHot ? styles.hot : ''}`}
                style={{ '--sw': group.color } as React.CSSProperties}
                aria-pressed={focus === group.key}
                onClick={() => setFocus(focus === group.key ? null : group.key)}
                onMouseEnter={() => setHover(group.key)}
                onFocus={() => setHover(group.key)}
                onBlur={() => setHover(null)}
              >
                <i aria-hidden />
                <span className="mono">{group.label}</span>
                <b>{fixed(rate.allowed + rate.rejected)}/s</b>
                <em>
                  {isHot ? t('live.limit') : count && count.rejected ? `429×${count.rejected}` : ''}
                </em>
              </button>
            );
          })}
          <span className={styles.legendHint}>{t('live.legendHint')}</span>
        </div>
      )}
    </section>
  );
}
