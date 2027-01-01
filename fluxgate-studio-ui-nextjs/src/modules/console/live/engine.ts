/**
 * Canvas engine of the Overview live row.
 *
 * One engine owns every live panel. It replays the rates of the latest settled window as moving
 * arrows, needles and bars, and redraws a still frame when motion is off, reduced, hidden or off
 * screen. The engine never sees raw identifiers, only the labels the feed already carries.
 */
import { rounded } from '@/lib/format';
import {
  arrowScale,
  type LiveFeed,
  type LiveSample,
  niceMax,
  OTHERS,
  peakRate,
  rateOf,
} from '@/lib/liveFeed';
import { BAD_RATE, WARN_RATE } from '@/lib/stats';

export type Motion = 'off' | 'calm' | 'lively';

export type PanelKind = 'topo' | 'xview' | 'gauges' | 'eq' | 'timeline';

export interface EngineLabels {
  limiter: string;
  clients: string;
  upstream: string;
  allowedTraffic: string;
  throughput: string;
  rejectRate: string;
  hottest: string;
  perSecond: string;
  requestsPerSecond: string;
  used: string;
  noValue: string;
  others: string;
  unassigned: string;
  limit: string;
  now: string;
  secondsAgo: (seconds: number) => string;
  ruleSets: (count: number) => string;
}

export interface Group {
  key: string;
  label: string;
  color: string;
}

export interface Rates {
  allowed: number;
  rejected: number;
}

interface Point {
  x: number;
  y: number;
}

interface Renderer {
  resize(): void;
  frame(dt: number): void;
  still(): void;
  reset?(): void;
  dispose?(): void;
}

const TAU = Math.PI * 2;
const MONO = 'ui-monospace, SF Mono, Menlo, Consolas, monospace';
/** Samples are replayed this long after they happened, so a poll lands before they are due. */
export const SAMPLE_LAG = 6000;
const XVIEW_SPAN = 60_000;

const PALETTE = {
  dark: ['#22d3ee', '#a78bfa', '#34d399', '#fbbf24', '#e879f9', '#60a5fa', '#2dd4bf', '#facc15'],
  light: ['#0e7490', '#6d28d9', '#047857', '#a64b08', '#a21caf', '#1d4ed8', '#0f766e', '#945b06'],
};
const OTHERS_COLOR = { dark: '#8c98b8', light: '#596a80' };
/** Arrows per second the topology aims for, so busy traffic stays readable. */
export const ARROW_BUDGET: Record<Motion, number> = { off: 0, calm: 14, lively: 36 };

function hex(color: string): [number, number, number] {
  let value = (color || '#888888').replace('#', '').trim();
  if (value.startsWith('rgb')) {
    const parts = value.match(/\d+(\.\d+)?/g)?.map(Number) ?? [136, 136, 136];
    return [parts[0], parts[1], parts[2]];
  }
  if (value.length === 3) {
    value = value
      .split('')
      .map((c) => c + c)
      .join('');
  }
  const n = parseInt(value.slice(0, 6), 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}

export function rgba(color: string, alpha: number): string {
  const [r, g, b] = hex(color);
  return `rgba(${r},${g},${b},${Math.max(0, Math.min(1, alpha))})`;
}

function fit(canvas: HTMLCanvasElement, ctx: CanvasRenderingContext2D): [number, number] {
  const rect = canvas.getBoundingClientRect();
  const dpr = Math.min(2, window.devicePixelRatio || 1);
  const w = Math.max(1, Math.round(rect.width));
  const h = Math.max(1, Math.round(rect.height));
  if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
    canvas.width = Math.round(w * dpr);
    canvas.height = Math.round(h * dpr);
  }
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  return [w, h];
}

function roundRect(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  r: number
) {
  ctx.beginPath();
  ctx.moveTo(x + r, y);
  ctx.arcTo(x + w, y, x + w, y + h, r);
  ctx.arcTo(x + w, y + h, x, y + h, r);
  ctx.arcTo(x, y + h, x, y, r);
  ctx.arcTo(x, y, x + w, y, r);
  ctx.closePath();
}

function text(
  ctx: CanvasRenderingContext2D,
  value: string,
  x: number,
  y: number,
  font: string,
  color: string,
  align: CanvasTextAlign = 'left'
) {
  ctx.font = font;
  ctx.fillStyle = color;
  ctx.textAlign = align;
  ctx.fillText(value, x, y);
}

function clip(ctx: CanvasRenderingContext2D, value: string, width: number): string {
  if (ctx.measureText(value).width <= width) return value;
  let out = value;
  while (out.length > 2 && ctx.measureText(`${out}…`).width > width) out = out.slice(0, -1);
  return `${out}…`;
}

function curve(x0: number, y0: number, x1: number, y1: number, t: number, out: Point) {
  const mx = (x0 + x1) / 2;
  const u = 1 - t;
  const a = u * u * u;
  const b = 3 * u * u * t;
  const c = 3 * u * t * t;
  const d = t * t * t;
  out.x = a * x0 + (b + c) * mx + d * x1;
  out.y = (a + b) * y0 + (c + d) * y1;
}

export class LiveEngine {
  feed: LiveFeed | null = null;
  motion: Motion = 'lively';
  dark = true;
  focus: string | null = null;
  hover: string | null = null;
  labels: EngineLabels;
  groups: Group[] = [];
  /** Rule sets at or over the critical reject rate in the latest window. */
  hot = new Set<string>();
  /** Requests per arrow, allowed and rejected. */
  scale = { allowed: 1, rejected: 1 };
  colors: Record<string, string> = {};
  font = 'Inter, system-ui, sans-serif';

  /** Target and displayed rates per group, the displayed one eases toward the target. */
  target = new Map<string, Rates>();
  shown = new Map<string, Rates>();
  totals = { target: { allowed: 0, rejected: 0 }, shown: { allowed: 0, rejected: 0 } };
  peak = 0;

  private renderers = new Map<PanelKind, Renderer>();
  private running = false;
  private raf = 0;
  private last = 0;
  frames = 0;
  private sampleBorn = new Map<string, number>();
  private listeners: ((group: string, rejected: boolean) => void)[] = [];
  /** Sample ids picked by dragging on the X View. */
  selection: Set<string> | null = null;
  onSelection: ((ids: Set<string> | null) => void) | null = null;

  constructor(labels: EngineLabels) {
    this.labels = labels;
  }

  // Configuration

  readColors() {
    if (typeof window === 'undefined') return;
    const css = getComputedStyle(document.documentElement);
    for (const name of [
      '--c-fg',
      '--c-fg2',
      '--c-muted',
      '--c-faint',
      '--c-line',
      '--c-line-strong',
      '--c-panel',
      '--c-panel2',
      '--c-bg',
      '--n-a',
      '--n-b',
      '--n-red',
      '--n-amber',
      '--n-ok',
    ]) {
      this.colors[name] = css.getPropertyValue(name).trim() || '#888888';
    }
    this.font = getComputedStyle(document.body).fontFamily || this.font;
  }

  color(name: string): string {
    return this.colors[name] ?? '#888888';
  }

  setFeed(feed: LiveFeed | null) {
    this.feed = feed;
    this.rebuild();
  }

  setTheme(dark: boolean) {
    this.dark = dark;
    this.readColors();
    this.rebuild();
  }

  setMotion(motion: Motion) {
    this.motion = motion;
    this.rebuild();
  }

  /** Legend selection and hover. Everything else dims while one is set. */
  setHighlight(focus: string | null, hover: string | null) {
    this.focus = focus;
    this.hover = hover;
  }

  listenSelection(listener: ((ids: Set<string> | null) => void) | null) {
    this.onSelection = listener;
  }

  setLabels(labels: EngineLabels) {
    this.labels = labels;
    this.rebuild();
  }

  /** Recomputes groups, targets and scales after the feed, theme or motion changed. */
  rebuild() {
    const feed = this.feed;
    this.groups = groupsFor(feed, this.dark, this.labels);
    const keys = this.groups.map((group) => group.key);
    const latest = feed?.windows[feed.windows.length - 1];
    this.target = new Map(keys.map((key) => [key, rateOf(latest, key)]));
    this.totals.target = rateOf(latest);
    this.hot = new Set();
    if (latest) {
      for (const [key, count] of Object.entries(latest.sets)) {
        const sum = count.allowed + count.rejected;
        if (key !== OTHERS && count.rejected > 0 && count.rejected / Math.max(1, sum) >= BAD_RATE) {
          this.hot.add(key);
        }
      }
    }
    this.peak = peakRate(feed);
    this.scale = arrowScales(this.totals.target, this.motion);
    for (const key of keys)
      if (!this.shown.has(key)) this.shown.set(key, { allowed: 0, rejected: 0 });
  }

  groupOf(key: string): Group | undefined {
    return this.groups.find((group) => group.key === key);
  }

  colorOf(key: string): string {
    return this.groupOf(key)?.color ?? OTHERS_COLOR[this.dark ? 'dark' : 'light'];
  }

  isDim(key: string): boolean {
    const focus = this.hover ?? this.focus;
    return !!focus && focus !== key;
  }

  /** Samples due on the replay clock, newest last. */
  samples(now: number): LiveSample[] {
    const play = now - SAMPLE_LAG;
    return (this.feed?.samples ?? []).filter(
      (sample) => sample.t <= play && sample.t > play - XVIEW_SPAN
    );
  }

  sampleBirth(sample: LiveSample, pnow: number): number {
    let born = this.sampleBorn.get(sample.id);
    if (born === undefined) {
      born = this.running ? pnow : 0;
      this.sampleBorn.set(sample.id, born);
      if (this.sampleBorn.size > 4000) {
        const keep = new Set((this.feed?.samples ?? []).map((entry) => entry.id));
        for (const id of this.sampleBorn.keys()) if (!keep.has(id)) this.sampleBorn.delete(id);
      }
    }
    return born;
  }

  /** Lowest remaining share among samples of the last ten seconds, with its rule set. */
  hottest(now: number): { used: number; ruleSetId: string } | null {
    const feed = this.feed;
    if (feed?.source === 'live') return feed.hottest ?? null;
    if (!feed?.samples) return null;
    const play = now - SAMPLE_LAG;
    let best: { used: number; ruleSetId: string } | null = null;
    for (const sample of feed.samples) {
      if (sample.t > play || sample.t < play - 10_000 || sample.ratio === null) continue;
      const used = (1 - sample.ratio) * 100;
      if (!best || used > best.used) best = { used, ruleSetId: sample.ruleSetId };
    }
    return best;
  }

  onArrow(listener: (group: string, rejected: boolean) => void) {
    this.listeners.push(listener);
  }

  // Panels

  attach(kind: PanelKind, canvas: HTMLCanvasElement) {
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    const make = {
      topo: Topology,
      xview: XView,
      gauges: Gauges,
      eq: Equalizer,
      timeline: Timeline,
    }[kind];
    const renderer = new make(this, canvas, ctx);
    renderer.resize();
    this.renderers.set(kind, renderer);
    if (!this.running) renderer.still();
  }

  detach(kind: PanelKind) {
    this.renderers.get(kind)?.dispose?.();
    this.renderers.delete(kind);
  }

  resize(kind?: PanelKind) {
    for (const [key, renderer] of this.renderers) {
      if (kind && key !== kind) continue;
      renderer.resize();
      // A new size empties the canvas, so it is drawn at once, also while the panels move.
      if (this.running) renderer.frame(0);
      else renderer.still();
    }
  }

  /** Draws one still frame on every panel, used when motion is paused. */
  redraw() {
    if (this.running) return;
    this.settle();
    for (const renderer of this.renderers.values()) renderer.still();
  }

  isRunning() {
    return this.running;
  }

  setRunning(on: boolean) {
    if (on === this.running) {
      if (!on) this.redraw();
      return;
    }
    this.running = on;
    if (on) {
      this.last = performance.now();
      this.raf = requestAnimationFrame(this.tick);
    } else {
      cancelAnimationFrame(this.raf);
      this.raf = 0;
      for (const renderer of this.renderers.values()) renderer.reset?.();
      this.redraw();
    }
  }

  destroy() {
    this.setRunning(false);
    for (const renderer of this.renderers.values()) renderer.dispose?.();
    this.renderers.clear();
    this.listeners = [];
  }

  private settle() {
    for (const [key, rate] of this.target) this.shown.set(key, { ...rate });
    this.totals.shown = { ...this.totals.target };
  }

  private ease(dt: number) {
    const k = Math.min(1, dt * 2.5);
    for (const [key, rate] of this.target) {
      const shown = this.shown.get(key) ?? { allowed: 0, rejected: 0 };
      shown.allowed += (rate.allowed - shown.allowed) * k;
      shown.rejected += (rate.rejected - shown.rejected) * k;
      this.shown.set(key, shown);
    }
    const total = this.totals;
    total.shown.allowed += (total.target.allowed - total.shown.allowed) * k;
    total.shown.rejected += (total.target.rejected - total.shown.rejected) * k;
  }

  emit(group: string, rejected: boolean) {
    for (const listener of this.listeners) listener(group, rejected);
  }

  private tick = (time: number) => {
    if (!this.running) return;
    const dt = Math.min(0.05, Math.max(0, (time - this.last) / 1000));
    this.last = time;
    this.ease(dt);
    for (const renderer of this.renderers.values()) renderer.frame(dt);
    this.frames++;
    this.raf = requestAnimationFrame(this.tick);
  };
}

/** Legend and color order of the groups in a feed, shared by the canvas and the legend. */
export function groupsFor(
  feed: LiveFeed | null,
  dark: boolean,
  labels: Pick<EngineLabels, 'others' | 'unassigned'>
): Group[] {
  const palette = PALETTE[dark ? 'dark' : 'light'];
  const keys = [...(feed?.ruleSets ?? [])];
  if (feed?.windows.some((window) => window.sets[OTHERS])) keys.push(OTHERS);
  return keys.map((key, index) => ({
    key,
    label:
      key === OTHERS
        ? labels.others
        : key === ''
          ? labels.unassigned
          : (feed?.labels?.[key] ?? key),
    color: key === OTHERS ? OTHERS_COLOR[dark ? 'dark' : 'light'] : palette[index % palette.length],
  }));
}

/** Requests per allowed arrow and per rejected arrow at the given rates. */
export function arrowScales(rate: Rates, motion: Motion): Rates {
  const budget = ARROW_BUDGET[motion] || ARROW_BUDGET.lively;
  return {
    allowed: arrowScale(rate.allowed, budget),
    rejected: arrowScale(rate.rejected, budget * 0.6),
  };
}

// Glow sprites are cached per color, drawing a radial gradient per particle is too slow.
const sprites = new Map<string, HTMLCanvasElement>();
function sprite(color: string): HTMLCanvasElement {
  const cached = sprites.get(color);
  if (cached) return cached;
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = 64;
  const g = canvas.getContext('2d');
  if (g) {
    const gradient = g.createRadialGradient(32, 32, 0, 32, 32, 32);
    gradient.addColorStop(0, rgba(color, 1));
    gradient.addColorStop(0.22, rgba(color, 0.5));
    gradient.addColorStop(1, rgba(color, 0));
    g.fillStyle = gradient;
    g.fillRect(0, 0, 64, 64);
  }
  sprites.set(color, canvas);
  return canvas;
}

function glow(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  r: number,
  color: string,
  alpha: number
) {
  if (alpha <= 0.01) return;
  ctx.globalAlpha = Math.min(1, alpha);
  ctx.drawImage(sprite(color), x - r, y - r, r * 2, r * 2);
  ctx.globalAlpha = 1;
}

abstract class Base implements Renderer {
  w = 0;
  h = 0;
  constructor(
    protected engine: LiveEngine,
    protected canvas: HTMLCanvasElement,
    protected ctx: CanvasRenderingContext2D
  ) {}
  resize() {
    [this.w, this.h] = fit(this.canvas, this.ctx);
  }
  abstract frame(dt: number): void;
  abstract still(): void;
  font(size: number, weight = 400) {
    return `${weight} ${size}px ${this.engine.font}`;
  }
}

interface Particle {
  group: string;
  ok: boolean;
  seg: 0 | 1 | 2;
  t: number;
  v: number;
  vb: number;
  a: number;
  off: number;
}

export function topologyColumns(width: number) {
  const compact = width < 600;
  const sw = Math.round(
    compact ? Math.min(128, width * 0.3) : Math.min(170, Math.max(112, width * 0.17))
  );
  const pw = Math.round(
    compact ? Math.min(110, width * 0.22) : Math.min(150, Math.max(104, width * 0.15))
  );
  return {
    compact,
    pad: compact ? 8 : 18,
    xc: Math.round(compact ? width * 0.12 : Math.max(118, width * 0.17)),
    xs: Math.round(width * (compact ? 0.48 : 0.5)),
    sw,
    xp: Math.round(width - pw / 2 - (compact ? 8 : 10)),
    pw,
  };
}

/** Topology. Clients on the left, rule sets inside the limiter, upstream on the right. */
class Topology extends Base {
  private parts: Particle[] = [];
  private rings: { x: number; y: number; r: number; a: number }[] = [];
  private sparks: { x: number; y: number; vx: number; vy: number; a: number }[] = [];
  private acc = new Map<string, { allowed: number; rejected: number }>();
  private pulse = new Map<string, { pass: number; red: number }>();
  private sinkGlow = 0;
  private tm = 0;
  private dash = 0;
  private pt: Point = { x: 0, y: 0 };
  private pt2: Point = { x: 0, y: 0 };
  private layout = {
    compact: false,
    pad: 18,
    top: 0,
    bottom: 0,
    xc: 0,
    xs: 0,
    sw: 0,
    xp: 0,
    pw: 0,
    sy: new Map<string, number>(),
    cy: 0,
    py: 0,
  };

  resize() {
    super.resize();
    const { w, h } = this;
    const L = this.layout;
    L.top = 40;
    L.bottom = h - 14;
    Object.assign(L, topologyColumns(w));
    L.cy = (L.top + L.bottom) / 2;
    L.py = L.cy;
    this.place();
  }

  private place() {
    const L = this.layout;
    const groups = this.engine.groups;
    L.sy = new Map(
      groups.map((group, index) => [
        group.key,
        L.top + 8 + ((index + 0.5) * (L.bottom - L.top - 12)) / Math.max(1, groups.length),
      ])
    );
  }

  reset() {
    this.parts = [];
    this.rings = [];
    this.sparks = [];
  }

  private spawn(dt: number) {
    const engine = this.engine;
    const cap = engine.motion === 'lively' ? 320 : 160;
    const duration = engine.motion === 'lively' ? 0.85 : 1.5;
    for (const group of engine.groups) {
      const rate = engine.target.get(group.key) ?? { allowed: 0, rejected: 0 };
      const acc = this.acc.get(group.key) ?? { allowed: Math.random(), rejected: Math.random() };
      acc.allowed += (rate.allowed / engine.scale.allowed) * dt;
      acc.rejected += (rate.rejected / engine.scale.rejected) * dt;
      for (const ok of [true, false]) {
        const field = ok ? 'allowed' : 'rejected';
        while (acc[field] >= 1) {
          // A random threshold keeps arrows from marching like a metronome.
          acc[field] -= 0.55 + Math.random() * 0.9;
          if (this.parts.length >= cap) {
            const index = this.parts.findIndex((part) => part.ok);
            if (index < 0) break;
            this.parts.splice(index, 1);
          }
          this.parts.push({
            group: group.key,
            ok,
            seg: 0,
            t: 0,
            v: (0.85 + Math.random() * 0.3) / duration,
            vb: 0,
            a: 1,
            off: (Math.random() - 0.5) * 10,
          });
          engine.emit(group.key, !ok);
        }
      }
      this.acc.set(group.key, acc);
    }
  }

  private seg0(part: Particle, t: number, out: Point) {
    const L = this.layout;
    curve(
      L.xc + 18,
      (this.engine.feed?.grouping === 'client' ? (L.sy.get(part.group) ?? L.cy) : L.cy) +
        part.off * 1.6,
      L.xs - L.sw / 2,
      (L.sy.get(part.group) ?? L.cy) + part.off,
      t,
      out
    );
  }

  private seg1(part: Particle, t: number, out: Point) {
    const L = this.layout;
    curve(
      L.xs + L.sw / 2,
      (L.sy.get(part.group) ?? L.cy) + part.off,
      L.xp - L.pw / 2,
      L.py + part.off * 1.4,
      t,
      out
    );
  }

  private pop(x: number, y: number) {
    if (this.rings.length < 40) this.rings.push({ x, y, r: 3, a: 1 });
    for (let k = 0; k < 6 && this.sparks.length < 160; k++) {
      const angle = Math.PI * (0.55 + Math.random() * 0.9);
      const speed = 60 + Math.random() * 100;
      this.sparks.push({ x, y, vx: Math.cos(angle) * speed, vy: Math.sin(angle) * speed, a: 1 });
    }
  }

  private chevrons(x0: number, y0: number, x1: number, y1: number, color: string) {
    const { ctx, pt, pt2 } = this;
    for (let k = 1; k <= 3; k++) {
      curve(x0, y0, x1, y1, k / 4, pt);
      curve(x0, y0, x1, y1, k / 4 - 0.03, pt2);
      const angle = Math.atan2(pt.y - pt2.y, pt.x - pt2.x);
      ctx.strokeStyle = color;
      ctx.lineWidth = 1.6;
      ctx.beginPath();
      ctx.moveTo(pt.x - Math.cos(angle - 0.6) * 5, pt.y - Math.sin(angle - 0.6) * 5);
      ctx.lineTo(pt.x, pt.y);
      ctx.lineTo(pt.x - Math.cos(angle + 0.6) * 5, pt.y - Math.sin(angle + 0.6) * 5);
      ctx.stroke();
    }
  }

  private edge(
    x0: number,
    y0: number,
    x1: number,
    y1: number,
    width: number,
    color: string,
    dim: boolean,
    anim: boolean
  ) {
    const { ctx } = this;
    const dark = this.engine.dark;
    const mx = (x0 + x1) / 2;
    ctx.beginPath();
    ctx.moveTo(x0, y0);
    ctx.bezierCurveTo(mx, y0, mx, y1, x1, y1);
    ctx.strokeStyle = rgba(color, dim ? 0.05 : dark ? 0.2 : 0.26);
    ctx.lineWidth = width;
    ctx.stroke();
    if (dim) return;
    if (anim) {
      ctx.setLineDash([2, 12]);
      ctx.lineDashOffset = -this.dash;
      ctx.strokeStyle = rgba(color, 0.55);
      ctx.lineWidth = 1.2;
      ctx.stroke();
      ctx.setLineDash([]);
    } else {
      this.chevrons(x0, y0, x1, y1, rgba(color, 0.85));
    }
  }

  private draw(anim: boolean) {
    const { ctx, engine, w, h } = this;
    const L = this.layout;
    const dark = engine.dark;
    const A = engine.color('--n-a');
    const B = engine.color('--n-b');
    const red = engine.color('--n-red');
    const fg = engine.color('--c-fg');
    const muted = engine.color('--c-muted');
    const panel = engine.color('--c-panel');
    const labels = engine.labels;
    ctx.clearRect(0, 0, w, h);
    this.place();
    const rates = anim ? engine.shown : engine.target;
    let maxIn = 0.001;
    for (const group of engine.groups) {
      const rate = rates.get(group.key);
      if (rate) maxIn = Math.max(maxIn, rate.allowed + rate.rejected);
    }
    const breach = engine.hot.size > 0;

    // Limiter frame.
    const fx = L.xs - L.sw / 2 - L.pad;
    const fw = L.sw + L.pad * 2;
    const fy = L.top - 12;
    const fh = L.bottom - L.top + 18;
    if (dark) glow(ctx, L.xs, (L.top + L.bottom) / 2, fh * 0.7, breach ? red : A, 0.1);
    roundRect(ctx, fx, fy, fw, fh, 12);
    ctx.fillStyle = rgba(engine.color('--c-panel2'), dark ? 0.6 : 0.85);
    ctx.fill();
    const gradient = ctx.createLinearGradient(fx, fy, fx + fw, fy + fh);
    gradient.addColorStop(0, rgba(A, 0.8));
    gradient.addColorStop(1, rgba(B, 0.8));
    ctx.lineWidth = breach ? 2 : 1.3;
    ctx.strokeStyle = breach
      ? rgba(red, anim ? 0.6 + 0.35 * Math.sin(this.tm * 7) : 0.9)
      : gradient;
    ctx.stroke();
    ctx.font = this.font(11.5, 650);
    text(ctx, clip(ctx, labels.limiter, fw), L.xs, fy - 9, ctx.font, fg, 'center');
    ctx.font = this.font(11, 600);
    text(ctx, clip(ctx, labels.clients, L.xc * 2 - 8), L.xc, fy - 9, ctx.font, muted, 'center');
    text(ctx, clip(ctx, labels.upstream, L.pw), L.xp, fy - 9, ctx.font, muted, 'center');

    // Edges, width follows the share of traffic.
    ctx.lineCap = 'round';
    for (const group of engine.groups) {
      const rate = rates.get(group.key);
      const n = rate ? rate.allowed + rate.rejected : 0;
      const y = L.sy.get(group.key) ?? L.cy;
      const dim = engine.isDim(group.key);
      if (n > 0)
        this.edge(
          L.xc + 18,
          engine.feed?.grouping === 'client' ? y : L.cy,
          L.xs - L.sw / 2,
          y,
          1 + 5.5 * Math.sqrt(n / maxIn),
          group.color,
          dim,
          anim
        );
      if (rate && rate.allowed > 0) {
        this.edge(
          L.xs + L.sw / 2,
          y,
          L.xp - L.pw / 2,
          L.py,
          1 + 4.5 * Math.sqrt(rate.allowed / maxIn),
          group.color,
          dim,
          anim
        );
      }
    }

    // Particles.
    if (anim) {
      const { pt, pt2 } = this;
      ctx.globalCompositeOperation = dark ? 'lighter' : 'source-over';
      for (const part of this.parts) {
        const back = part.seg === 2;
        const color = back ? red : engine.colorOf(part.group);
        const alpha = part.a * (engine.isDim(part.group) ? 0.1 : 1);
        const tail = back ? Math.min(1, part.t + 0.06) : Math.max(0, part.t - 0.07);
        if (part.seg === 1) {
          this.seg1(part, part.t, pt);
          this.seg1(part, tail, pt2);
        } else {
          this.seg0(part, part.t, pt);
          this.seg0(part, tail, pt2);
        }
        ctx.strokeStyle = rgba(color, 0.5 * alpha);
        ctx.lineWidth = back ? 2.2 : 1.6;
        ctx.beginPath();
        ctx.moveTo(pt2.x, pt2.y);
        ctx.lineTo(pt.x, pt.y);
        ctx.stroke();
        if (dark) glow(ctx, pt.x, pt.y, back ? 10 : 6.5, color, 0.75 * alpha);
        ctx.fillStyle = rgba(color, alpha);
        ctx.beginPath();
        ctx.arc(pt.x, pt.y, back ? 2.3 : 1.8, 0, TAU);
        ctx.fill();
      }
      for (const ring of this.rings) {
        ctx.strokeStyle = rgba(red, ring.a);
        ctx.lineWidth = 2;
        ctx.beginPath();
        ctx.arc(ring.x, ring.y, ring.r, 0, TAU);
        ctx.stroke();
      }
      for (const spark of this.sparks) {
        ctx.strokeStyle = rgba(red, spark.a);
        ctx.lineWidth = 1.5;
        ctx.beginPath();
        ctx.moveTo(spark.x, spark.y);
        ctx.lineTo(spark.x - spark.vx * 0.03, spark.y - spark.vy * 0.03);
        ctx.stroke();
      }
      ctx.globalCompositeOperation = 'source-over';
    }

    // Rule set nodes inside the limiter.
    for (const group of engine.groups) {
      const y = L.sy.get(group.key) ?? L.cy;
      const x = L.xs - L.sw / 2;
      const pulse = this.pulse.get(group.key) ?? { pass: 0, red: 0 };
      const rate = engine.target.get(group.key);
      const rejecting = !!rate && rate.rejected > 0;
      const hot = engine.hot.has(group.key);
      const redA = anim ? Math.max(pulse.red, hot ? 0.5 : 0) : hot ? 0.8 : rejecting ? 0.45 : 0;
      const dim = engine.isDim(group.key);
      if (dark && !dim)
        glow(
          ctx,
          L.xs,
          y,
          L.sw * 0.55,
          redA > 0.02 ? red : group.color,
          0.3 * Math.max(anim ? pulse.pass : 0.25, redA)
        );
      roundRect(ctx, x, y - 14, L.sw, 28, 7);
      ctx.fillStyle = panel;
      ctx.fill();
      if (redA > 0.02) {
        ctx.fillStyle = rgba(red, 0.35 * redA);
        ctx.fill();
      }
      ctx.strokeStyle = redA > 0.3 ? red : rgba(group.color, dim ? 0.25 : 0.85);
      ctx.lineWidth = 1.3;
      ctx.stroke();
      ctx.font = `500 10.5px ${MONO}`;
      text(
        ctx,
        clip(ctx, group.label, L.sw - 14),
        L.xs,
        y + (L.compact && hot ? 9 : 4),
        `500 10.5px ${MONO}`,
        dim ? muted : fg,
        'center'
      );
      if (!L.compact && rate && rate.rejected > 0) {
        text(
          ctx,
          `429 ${rate.rejected.toFixed(rate.rejected < 10 ? 1 : 0)}/s`,
          x - 8,
          y + 18,
          this.font(10, 700),
          red,
          'right'
        );
      }
      if (hot) {
        const badgeY = L.compact ? y - 14 : y - 22;
        roundRect(ctx, x + L.sw - 38, badgeY, 36, 14, 3);
        ctx.fillStyle = red;
        ctx.fill();
        text(
          ctx,
          labels.limit,
          x + L.sw - 20,
          badgeY + 10.5,
          this.font(9, 800),
          dark ? '#070a12' : '#ffffff',
          'center'
        );
      }
    }

    // Upstream node.
    {
      const x = L.xp - L.pw / 2;
      const y = L.py;
      const level = anim ? this.sinkGlow : 0.3;
      if (dark) glow(ctx, L.xp, y, L.pw * 0.5, A, 0.35 * level);
      roundRect(ctx, x, y - 19, L.pw, 38, 7);
      ctx.fillStyle = panel;
      ctx.fill();
      ctx.strokeStyle = rgba(A, 0.45 + 0.5 * level);
      ctx.lineWidth = 1.2;
      ctx.stroke();
      ctx.font = this.font(11, 600);
      text(ctx, clip(ctx, labels.allowedTraffic, L.pw - 8), L.xp, y - 3, ctx.font, fg, 'center');
      const allowed = (anim ? engine.totals.shown : engine.totals.target).allowed;
      text(
        ctx,
        `${allowed.toFixed(allowed < 10 ? 1 : 0)}${labels.perSecond}`,
        L.xp,
        y + 11,
        `10px ${MONO}`,
        muted,
        'center'
      );
    }

    if (engine.feed?.grouping === 'client') {
      for (const group of engine.groups) {
        const y = L.sy.get(group.key) ?? L.cy;
        ctx.globalAlpha = engine.isDim(group.key) ? 0.25 : 1;
        ctx.beginPath();
        ctx.arc(L.xc, y, 9, 0, TAU);
        ctx.fillStyle = panel;
        ctx.fill();
        ctx.strokeStyle = group.color;
        ctx.lineWidth = 2;
        ctx.stroke();
        const rate = rates.get(group.key);
        text(
          ctx,
          `${((rate?.allowed ?? 0) + (rate?.rejected ?? 0)).toFixed(1)}/s`,
          L.compact ? L.xc : L.xc - 16,
          y + (L.compact ? 22 : 4),
          `10px ${MONO}`,
          fg,
          L.compact ? 'center' : 'right'
        );
      }
      ctx.globalAlpha = 1;
    } else {
      const total = anim ? engine.totals.shown : engine.totals.target;
      const n = total.allowed + total.rejected;
      const radius = 9 + 6 * Math.min(1, n / Math.max(1, engine.peak));
      const y = L.cy;
      if (dark) glow(ctx, L.xc, y, radius * 3.2, A, 0.3);
      ctx.beginPath();
      ctx.arc(L.xc, y, radius, 0, TAU);
      ctx.fillStyle = panel;
      ctx.fill();
      ctx.lineWidth = 1.6;
      ctx.strokeStyle = A;
      ctx.stroke();
      ctx.beginPath();
      ctx.arc(L.xc, y, radius * 0.42, 0, TAU);
      ctx.fillStyle = rgba(A, 0.9);
      ctx.fill();
      text(
        ctx,
        `${n.toFixed(n < 10 ? 1 : 0)}${labels.perSecond}`,
        L.xc,
        y + radius + 16,
        `10.5px ${MONO}`,
        muted,
        'center'
      );
      text(
        ctx,
        labels.ruleSets(engine.groups.filter((group) => group.key !== OTHERS).length),
        L.xc,
        y + radius + 30,
        this.font(10),
        muted,
        'center'
      );
    }
  }

  frame(dt: number) {
    this.tm += dt;
    this.dash = (this.dash + dt * (this.engine.motion === 'lively' ? 48 : 22)) % 1000;
    this.spawn(dt);
    for (const pulse of this.pulse.values()) {
      pulse.pass = Math.max(0, pulse.pass - dt * 2.2);
      pulse.red = Math.max(0, pulse.red - dt * 1.5);
    }
    this.sinkGlow = Math.max(0, this.sinkGlow - dt * 1.8);
    const L = this.layout;
    for (let i = this.parts.length - 1; i >= 0; i--) {
      const part = this.parts[i];
      if (part.seg === 2) {
        part.t -= part.vb * dt;
        part.vb *= Math.max(0, 1 - 2.4 * dt);
        part.a -= dt * 1.05;
        if (part.a <= 0 || part.t <= 0) this.parts.splice(i, 1);
        continue;
      }
      part.t += part.v * dt;
      if (part.t < 1) continue;
      const pulse = this.pulse.get(part.group) ?? { pass: 0, red: 0 };
      this.pulse.set(part.group, pulse);
      if (part.seg === 1) {
        this.parts.splice(i, 1);
        this.sinkGlow = Math.min(1, this.sinkGlow + 0.12);
      } else if (part.ok) {
        part.seg = 1;
        part.t = 0;
        pulse.pass = Math.min(1, pulse.pass + 0.2);
      } else {
        part.seg = 2;
        part.t = 1;
        part.vb = part.v * 1.1;
        pulse.red = 1;
        this.pop(L.xs - L.sw / 2, (L.sy.get(part.group) ?? L.cy) + part.off);
      }
    }
    for (let i = this.rings.length - 1; i >= 0; i--) {
      const ring = this.rings[i];
      ring.r += dt * 60;
      ring.a -= dt * 1.6;
      if (ring.a <= 0) this.rings.splice(i, 1);
    }
    for (let i = this.sparks.length - 1; i >= 0; i--) {
      const spark = this.sparks[i];
      spark.x += spark.vx * dt;
      spark.y += spark.vy * dt;
      spark.vx *= 1 - 2 * dt;
      spark.vy *= 1 - 2 * dt;
      spark.a -= dt * 1.8;
      if (spark.a <= 0) this.sparks.splice(i, 1);
    }
    this.draw(true);
  }

  still() {
    this.reset();
    this.draw(false);
  }
}

/** X View. Each sampled decision is a dot, height is the share of tokens left. */
class XView extends Base {
  private drag: { x0: number; y0: number; x1: number; y1: number } | null = null;
  private readonly PL = 46;
  private readonly PR = 10;
  private readonly PT = 10;
  private readonly PB = 22;

  constructor(engine: LiveEngine, canvas: HTMLCanvasElement, ctx: CanvasRenderingContext2D) {
    super(engine, canvas, ctx);
    canvas.addEventListener('pointerdown', this.down);
    canvas.addEventListener('pointermove', this.move);
    canvas.addEventListener('pointerup', this.up);
  }

  dispose() {
    this.canvas.removeEventListener('pointerdown', this.down);
    this.canvas.removeEventListener('pointermove', this.move);
    this.canvas.removeEventListener('pointerup', this.up);
  }

  private geo() {
    const pw = this.w - this.PL - this.PR;
    const ph = this.h - this.PT - this.PB;
    const band = Math.max(16, ph * 0.12);
    return { pw, ph, band, top: ph - band - 6 };
  }

  private yOf(sample: LiveSample, g: ReturnType<XView['geo']>, jitter: number) {
    if (!sample.allowed) return this.PT + g.ph - g.band + 3 + jitter * (g.band - 6);
    return this.PT + g.top * (1 - (sample.ratio ?? 1));
  }

  private xOf(sample: LiveSample, g: ReturnType<XView['geo']>, play: number) {
    return this.PL + g.pw * (1 - (play - sample.t) / XVIEW_SPAN);
  }

  private pos(event: PointerEvent): [number, number] {
    const rect = this.canvas.getBoundingClientRect();
    return [event.clientX - rect.left, event.clientY - rect.top];
  }

  private down = (event: PointerEvent) => {
    const [x, y] = this.pos(event);
    this.drag = { x0: x, y0: y, x1: x, y1: y };
    try {
      this.canvas.setPointerCapture(event.pointerId);
    } catch {
      // Capture can fail when the pointer is already gone.
    }
  };

  private move = (event: PointerEvent) => {
    if (!this.drag) return;
    [this.drag.x1, this.drag.y1] = this.pos(event);
    if (!this.engine.isRunning()) this.draw(false);
  };

  private up = () => {
    const drag = this.drag;
    if (!drag) return;
    this.drag = null;
    const x0 = Math.min(drag.x0, drag.x1);
    const x1 = Math.max(drag.x0, drag.x1);
    const y0 = Math.min(drag.y0, drag.y1);
    const y1 = Math.max(drag.y0, drag.y1);
    let selection: Set<string> | null = null;
    if (x1 - x0 > 4 || y1 - y0 > 4) {
      const g = this.geo();
      const play = Date.now() - SAMPLE_LAG;
      selection = new Set(
        this.engine
          .samples(Date.now())
          .filter((sample) => {
            if (sample.allowed && sample.ratio === null) return false;
            const x = this.xOf(sample, g, play);
            const y = this.yOf(sample, g, jitterOf(sample.id));
            return x >= x0 && x <= x1 && y >= y0 && y <= y1 && !this.engine.isDim(sample.ruleSetId);
          })
          .map((sample) => sample.id)
      );
    }
    this.engine.selection = selection;
    this.engine.onSelection?.(selection);
    if (!this.engine.isRunning()) this.draw(false);
  };

  private draw(anim: boolean) {
    const { ctx, engine, w, h } = this;
    ctx.clearRect(0, 0, w, h);
    const g = this.geo();
    const now = Date.now();
    const play = now - SAMPLE_LAG;
    const pnow = performance.now();
    const red = engine.color('--n-red');
    const muted = engine.color('--c-muted');
    const labels = engine.labels;
    ctx.lineWidth = 1;
    ctx.strokeStyle = rgba(engine.color('--c-line-strong'), 0.45);
    for (const [share, label] of [
      [1, '100%'],
      [0.5, '50%'],
      [0, '0%'],
    ] as const) {
      const y = Math.round(this.PT + g.top * (1 - share)) + 0.5;
      ctx.beginPath();
      ctx.moveTo(this.PL, y);
      ctx.lineTo(w - this.PR, y);
      ctx.stroke();
      text(ctx, label, this.PL - 6, y + 3, this.font(10), muted, 'right');
    }
    ctx.fillStyle = rgba(red, 0.1);
    ctx.fillRect(this.PL, this.PT + g.ph - g.band, g.pw, g.band);
    text(
      ctx,
      '429',
      this.PL - 6,
      this.PT + g.ph - g.band / 2 + 3,
      this.font(10, 700),
      red,
      'right'
    );
    text(ctx, labels.secondsAgo(60), this.PL + 16, h - 6, this.font(10), muted, 'center');
    text(ctx, labels.secondsAgo(30), this.PL + g.pw / 2, h - 6, this.font(10), muted, 'center');
    text(
      ctx,
      labels.secondsAgo(SAMPLE_LAG / 1000),
      w - this.PR,
      h - 6,
      this.font(10),
      muted,
      'right'
    );
    const selection = engine.selection && engine.selection.size ? engine.selection : null;
    if (engine.dark && anim) ctx.globalCompositeOperation = 'lighter';
    for (const sample of engine.samples(now)) {
      if (sample.allowed && sample.ratio === null) continue;
      const x = this.xOf(sample, g, play);
      if (x < this.PL) continue;
      let y = this.yOf(sample, g, jitterOf(sample.id));
      const dim = engine.isDim(sample.ruleSetId) || (!!selection && !selection.has(sample.id));
      const color = sample.allowed
        ? engine.colorOf(engine.groupOf(sample.ruleSetId) ? sample.ruleSetId : OTHERS)
        : red;
      const born = engine.sampleBirth(sample, pnow);
      const age = born ? pnow - born : 9999;
      if (anim && age < 420 && !dim) {
        const q = age / 420;
        ctx.strokeStyle = rgba(color, 0.7 * (1 - q));
        ctx.beginPath();
        ctx.arc(x, y - (1 - q) * (1 - q) * 10, 2 + 8 * q, 0, TAU);
        ctx.stroke();
        y -= (1 - q) * (1 - q) * 10;
      }
      ctx.fillStyle = rgba(color, dim ? 0.08 : sample.allowed ? (engine.dark ? 0.7 : 0.8) : 0.95);
      const size = selection && selection.has(sample.id) ? 5.5 : sample.allowed ? 3.4 : 4;
      ctx.fillRect(x - size / 2, y - size / 2, size, size);
    }
    ctx.globalCompositeOperation = 'source-over';
    if (this.drag) {
      const d = this.drag;
      const x0 = Math.min(d.x0, d.x1);
      const y0 = Math.min(d.y0, d.y1);
      ctx.fillStyle = rgba(engine.color('--n-a'), 0.1);
      ctx.fillRect(x0, y0, Math.abs(d.x1 - d.x0), Math.abs(d.y1 - d.y0));
      ctx.setLineDash([4, 3]);
      ctx.strokeStyle = engine.color('--n-a');
      ctx.strokeRect(x0 + 0.5, y0 + 0.5, Math.abs(d.x1 - d.x0), Math.abs(d.y1 - d.y0));
      ctx.setLineDash([]);
    }
  }

  frame() {
    this.draw(true);
  }

  still() {
    this.draw(false);
  }
}

function jitterOf(id: string): number {
  let hash = 0;
  for (let i = 0; i < id.length; i++) hash = (hash * 31 + id.charCodeAt(i)) | 0;
  return ((hash >>> 0) % 1000) / 1000;
}

interface Dial {
  label: string;
  unit: string;
  max: number;
  warn: number | null;
  red: number | null;
  value: number | null;
  v: number;
  vel: number;
  shown: number;
  digits: number;
  sub: string;
  hot: boolean;
}

/** Speedometers with a spring needle and a redline. */
class Gauges extends Base {
  private tm = 0;
  private dials: Dial[] = [];

  private targets() {
    const engine = this.engine;
    const labels = engine.labels;
    const total = engine.totals.target;
    const sum = total.allowed + total.rejected;
    const hottest = engine.hottest(Date.now());
    const max = niceMax(Math.max(engine.peak, sum) * 1.15);
    const next: Omit<Dial, 'v' | 'vel' | 'shown'>[] = [
      {
        label: labels.throughput,
        unit: labels.requestsPerSecond,
        max,
        warn: null,
        red: null,
        value: sum,
        digits: sum < 10 ? 1 : 0,
        sub: '',
        hot: false,
      },
      {
        label: labels.rejectRate,
        unit: '%',
        max: 20,
        warn: WARN_RATE * 100,
        red: BAD_RATE * 100,
        value: sum ? (total.rejected / sum) * 100 : 0,
        digits: 1,
        sub: '',
        hot: false,
      },
      {
        label: labels.hottest,
        unit: labels.used,
        max: 100,
        warn: 75,
        red: 90,
        value: hottest ? hottest.used : null,
        digits: 0,
        sub: hottest ? hottest.ruleSetId || labels.unassigned : labels.noValue,
        hot: !!hottest && hottest.used >= 90,
      },
    ];
    this.dials = next.map((dial, index) => {
      const previous = this.dials[index];
      return {
        ...dial,
        v: previous?.v ?? 0,
        vel: previous?.vel ?? 0,
        shown: previous?.shown ?? 0,
      };
    });
  }

  private arc(
    cx: number,
    cy: number,
    r: number,
    a0: number,
    a1: number,
    color: string,
    width: number
  ) {
    const { ctx } = this;
    ctx.strokeStyle = color;
    ctx.lineWidth = width;
    ctx.beginPath();
    ctx.arc(cx, cy, r, a0, a1);
    ctx.stroke();
  }

  private dial(d: Dial, cx: number, cy: number, R: number, anim: boolean) {
    const { ctx, engine } = this;
    const a0 = Math.PI * 0.75;
    const sweep = Math.PI * 1.5;
    const A = engine.color('--n-a');
    const red = engine.color('--n-red');
    const amber = engine.color('--n-amber');
    const fg = engine.color('--c-fg');
    const muted = engine.color('--c-muted');
    const angle = (value: number) => a0 + sweep * Math.max(0, Math.min(1, value / d.max));
    const over = d.red !== null && d.value !== null && d.value >= d.red;
    ctx.lineCap = 'butt';
    this.arc(
      cx,
      cy,
      R,
      angle(0),
      angle(d.max),
      rgba(engine.color('--c-line-strong'), 0.45),
      R * 0.1
    );
    if (d.warn !== null && d.red !== null) {
      this.arc(cx, cy, R, angle(0), angle(d.warn), rgba(A, 0.4), R * 0.1);
      this.arc(cx, cy, R, angle(d.warn), angle(d.red), rgba(amber, 0.6), R * 0.1);
      if (engine.dark && over) {
        ctx.save();
        ctx.shadowColor = red;
        ctx.shadowBlur = anim ? 10 + 8 * Math.sin(this.tm * 8) : 12;
        this.arc(cx, cy, R, angle(d.red), angle(d.max), red, R * 0.15);
        ctx.restore();
      } else {
        this.arc(cx, cy, R, angle(d.red), angle(d.max), rgba(red, 0.9), R * 0.15);
      }
    } else {
      this.arc(cx, cy, R, angle(0), angle(d.max), rgba(A, 0.35), R * 0.1);
    }
    if (d.value !== null)
      this.arc(cx, cy, R * 0.8, angle(0), angle(d.v), rgba(over ? red : A, 0.9), R * 0.04);
    for (let k = 0; k <= 20; k++) {
      const a = a0 + (sweep * k) / 20;
      const r1 = R * (k % 5 ? 0.86 : 0.83);
      const r2 = R * 0.9;
      ctx.strokeStyle = rgba(muted, k % 5 ? 0.5 : 0.9);
      ctx.lineWidth = k % 5 ? 1 : 1.6;
      ctx.beginPath();
      ctx.moveTo(cx + Math.cos(a) * r1, cy + Math.sin(a) * r1);
      ctx.lineTo(cx + Math.cos(a) * r2, cy + Math.sin(a) * r2);
      ctx.stroke();
      if (k % 5 === 0) {
        text(
          ctx,
          compact((d.max * k) / 20),
          cx + Math.cos(a) * R * 0.68,
          cy + Math.sin(a) * R * 0.68 + 3,
          this.font(9.5),
          muted,
          'center'
        );
      }
    }
    if (d.value !== null) {
      const an = angle(d.v);
      const nx = cx + Math.cos(an) * R * 0.86;
      const ny = cy + Math.sin(an) * R * 0.86;
      if (engine.dark) glow(ctx, nx, ny, 12, over ? red : A, 0.85);
      ctx.strokeStyle = over ? red : fg;
      ctx.lineWidth = 2.6;
      ctx.lineCap = 'round';
      ctx.beginPath();
      ctx.moveTo(cx - Math.cos(an) * R * 0.1, cy - Math.sin(an) * R * 0.1);
      ctx.lineTo(nx, ny);
      ctx.stroke();
    }
    ctx.beginPath();
    ctx.arc(cx, cy, 5, 0, TAU);
    ctx.fillStyle = engine.color('--c-panel2');
    ctx.fill();
    ctx.strokeStyle = over ? red : A;
    ctx.lineWidth = 2;
    ctx.stroke();
    const size = Math.round(Math.max(16, R * 0.26));
    // The needle never points straight down, so the number stands there and below the marks of the
    // scale. A small dial has room for it only below the ring.
    const line = cy + R * (R < 60 ? 1 : 0.76);
    text(
      ctx,
      d.value === null ? '–' : rounded(d.shown, d.digits),
      cx,
      line,
      this.font(size, 650),
      over ? red : fg,
      'center'
    );
    text(ctx, d.unit, cx, line + 13, this.font(10.5), muted, 'center');
    text(ctx, d.label, cx, line + 30, this.font(11.5, 600), fg, 'center');
    if (d.sub) {
      ctx.font = `10.5px ${MONO}`;
      text(
        ctx,
        clip(ctx, d.sub, R * 2.2),
        cx,
        line + 44,
        `10.5px ${MONO}`,
        d.hot ? red : muted,
        'center'
      );
    }
  }

  private draw(anim: boolean) {
    const { ctx, w, h } = this;
    ctx.clearRect(0, 0, w, h);
    const cw = w / 3;
    const R = Math.max(30, Math.min(cw * 0.36, (h - 64) * 0.56));
    this.dials.forEach((d, k) => this.dial(d, cw * (k + 0.5), R + 14, R, anim));
  }

  frame(dt: number) {
    this.tm += dt;
    this.targets();
    for (const d of this.dials) {
      const goal = d.value ?? 0;
      const acc = (goal - d.v) * 38 - d.vel * 7.5;
      d.vel += acc * dt;
      d.v = Math.max(0, Math.min(d.max * 1.04, d.v + d.vel * dt));
      // The needle swings and stops at the end of its scale. The number goes straight to the value
      // and takes the last small step at once, or it would be rounded from just below it.
      const rest = goal - d.shown;
      d.shown = Math.abs(rest) < 0.001 ? goal : d.shown + rest * Math.min(1, dt * 9);
    }
    this.draw(true);
  }

  still() {
    this.targets();
    for (const d of this.dials) {
      d.v = d.value ?? 0;
      d.vel = 0;
      d.shown = d.v;
    }
    this.draw(false);
  }
}

function compact(value: number): string {
  if (value >= 10_000) return `${Math.round(value / 1000)}k`;
  if (value >= 1000) return `${(value / 1000).toFixed(1).replace(/\.0$/, '')}k`;
  return String(Math.round(value));
}

/** Equalizer. One LED bar per group, peak hold, red cap when rejecting. */
class Equalizer extends Base {
  private level = new Map<string, number>();
  private peak = new Map<string, number>();
  private peakAt = new Map<string, number>();
  private scaleMax = 10;
  private readonly SEG = 16;

  private draw(anim: boolean) {
    const { ctx, engine, w, h } = this;
    ctx.clearRect(0, 0, w, h);
    const groups = engine.groups;
    const n = Math.max(1, groups.length);
    const top = 22;
    const bottom = 30;
    const bw = (w - 16) / n;
    const barW = Math.min(46, bw * 0.62);
    const sh = (h - top - bottom) / this.SEG;
    const red = engine.color('--n-red');
    const amber = engine.color('--n-amber');
    const muted = engine.color('--c-muted');
    groups.forEach((group, i) => {
      const x = 8 + i * bw + (bw - barW) / 2;
      const value = this.level.get(group.key) ?? 0;
      const lit = Math.round(Math.min(1, value / this.scaleMax) * this.SEG);
      const dim = engine.isDim(group.key);
      const rate = engine.target.get(group.key);
      const rejecting = !!rate && rate.rejected > 0;
      for (let s = 0; s < this.SEG; s++) {
        const y = h - bottom - (s + 1) * sh;
        const fraction = (s + 1) / this.SEG;
        const on = s < lit;
        let color = fraction <= 0.6 ? group.color : fraction <= 0.85 ? amber : red;
        if (rejecting && s === lit - 1) color = red;
        ctx.fillStyle = on
          ? rgba(color, dim ? 0.15 : 0.92)
          : rgba(engine.color('--c-line-strong'), engine.dark ? 0.28 : 0.4);
        ctx.fillRect(x, y + 1, barW, Math.max(1, sh - 2.2));
      }
      if (engine.dark && lit && !dim && anim) {
        glow(
          ctx,
          x + barW / 2,
          h - bottom - lit * sh + sh / 2,
          barW * 0.7,
          rejecting ? red : group.color,
          0.35
        );
      }
      const py =
        h - bottom - Math.min(1, (this.peak.get(group.key) ?? 0) / this.scaleMax) * this.SEG * sh;
      ctx.fillStyle = rgba(engine.color('--c-fg'), dim ? 0.2 : 0.85);
      ctx.fillRect(x, py - 1.5, barW, 2);
      text(
        ctx,
        `${value.toFixed(value < 10 ? 1 : 0)}/s`,
        x + barW / 2,
        Math.max(12, py - 6),
        this.font(10.5, 600),
        rejecting ? red : engine.color('--c-fg2'),
        'center'
      );
      ctx.font = `10px ${MONO}`;
      text(
        ctx,
        clip(ctx, group.label, bw - 4),
        x + barW / 2,
        h - bottom + 14,
        `10px ${MONO}`,
        dim ? rgba(muted, 0.5) : muted,
        'center'
      );
      if (engine.hot.has(group.key))
        text(
          ctx,
          engine.labels.limit,
          x + barW / 2,
          h - bottom + 26,
          this.font(9, 800),
          red,
          'center'
        );
    });
  }

  frame(dt: number) {
    const now = performance.now();
    let max = 0;
    for (const group of this.engine.groups) {
      const rate = this.engine.shown.get(group.key) ?? { allowed: 0, rejected: 0 };
      const goal = rate.allowed + rate.rejected;
      const key = group.key;
      const level =
        (this.level.get(key) ?? 0) + (goal - (this.level.get(key) ?? 0)) * Math.min(1, dt * 9);
      this.level.set(key, level);
      const peak = this.peak.get(key) ?? 0;
      if (level >= peak) {
        this.peak.set(key, level);
        this.peakAt.set(key, now);
      } else if (now - (this.peakAt.get(key) ?? 0) > 1200) {
        this.peak.set(key, Math.max(level, peak - this.scaleMax * 0.3 * dt));
      }
      max = Math.max(max, this.peak.get(key) ?? 0);
    }
    this.scaleMax += (Math.max(5, max * 1.18) - this.scaleMax) * Math.min(1, dt * 1.2);
    this.draw(true);
  }

  still() {
    let max = 0;
    for (const group of this.engine.groups) {
      const rate = this.engine.target.get(group.key) ?? { allowed: 0, rejected: 0 };
      const value = rate.allowed + rate.rejected;
      this.level.set(group.key, value);
      this.peak.set(group.key, value);
      max = Math.max(max, value);
    }
    this.scaleMax = Math.max(5, max * 1.18);
    this.draw(false);
  }
}

class Timeline extends Base {
  private draw() {
    const { ctx, engine, w, h } = this;
    ctx.clearRect(0, 0, w, h);
    const windows = engine.feed?.windows ?? [];
    const groups = engine.groups;
    if (!windows.length || !groups.length) return;
    const left = Math.min(210, w * 0.35);
    const top = 22;
    const row = (h - top - 22) / groups.length;
    const step = (w - left - 12) / windows.length;
    const maximum = Math.max(
      1,
      ...windows.flatMap((window) => Object.values(window.sets).map((c) => c.allowed + c.rejected))
    );
    text(ctx, engine.labels.secondsAgo(60), left, 12, this.font(10), engine.color('--c-muted'));
    text(ctx, engine.labels.now, w - 12, 12, this.font(10), engine.color('--c-muted'), 'right');
    groups.forEach((group, index) => {
      const y = top + index * row;
      ctx.globalAlpha = engine.isDim(group.key) ? 0.22 : 1;
      ctx.font = `10px ${MONO}`;
      text(
        ctx,
        clip(ctx, group.label, left - 18),
        left - 12,
        y + row / 2 + 3,
        `10px ${MONO}`,
        engine.color('--c-fg'),
        'right'
      );
      windows.forEach((window, column) => {
        const count = window.sets[group.key];
        const sum = count ? count.allowed + count.rejected : 0;
        const x = left + column * step;
        ctx.fillStyle = engine.color('--c-panel2');
        ctx.fillRect(x + 1, y + 2, Math.max(1, step - 3), row - 4);
        if (!count || !sum) return;
        const height = Math.max(2, (row - 6) * Math.sqrt(sum / maximum));
        const redHeight = (height * count.rejected) / sum;
        ctx.fillStyle = group.color;
        ctx.fillRect(x + 1, y + row - 3 - height, Math.max(1, step - 3), height);
        ctx.fillStyle = engine.color('--n-red');
        ctx.fillRect(x + 1, y + row - 3 - redHeight, Math.max(1, step - 3), redHeight);
      });
    });
    ctx.globalAlpha = 1;
  }
  frame() {
    this.draw();
  }
  still() {
    this.draw();
  }
}
