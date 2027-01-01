import { afterEach, describe, expect, it, vi } from 'vitest';

import { type EngineLabels, LiveEngine, topologyColumns } from './engine';

describe('topology columns', () => {
  it.each([160, 216, 264, 286, 334, 390, 600, 654, 704, 768, 1280])(
    'keeps client nodes, limiter frame and upstream apart at canvas width %i',
    (width) => {
      const layout = topologyColumns(width);
      const frameLeft = layout.xs - layout.sw / 2 - layout.pad;
      const frameRight = layout.xs + layout.sw / 2 + layout.pad;
      const upstreamLeft = layout.xp - layout.pw / 2;
      expect(frameLeft - (layout.xc + 15)).toBeGreaterThanOrEqual(8);
      expect(upstreamLeft - frameRight).toBeGreaterThanOrEqual(8);
      expect(layout.xs - layout.sw / 2).toBeGreaterThan(layout.xc + 18);
      expect(layout.xp + layout.pw / 2).toBeLessThanOrEqual(width - 7);
      expect(layout.xc - 15).toBeGreaterThanOrEqual(4);
    }
  );
});

const RED = '#ff0000';

interface Drawn {
  word: string;
  color: unknown;
  hub: number;
  left: number;
  right: number;
  top: number;
  bottom: number;
}

/** The gauges draw on a canvas that only notes each text with its place, color and hub. */
function gauges({ allowed = 100, rejected = 0, used = 50, width = 900 }) {
  let texts: Drawn[] = [];
  let hub = 0;
  let frame: FrameRequestCallback = () => undefined;
  vi.stubGlobal('window', { devicePixelRatio: 1 });
  vi.stubGlobal('requestAnimationFrame', (next: FrameRequestCallback) => {
    frame = next;
    return 1;
  });
  vi.stubGlobal('cancelAnimationFrame', () => undefined);
  const pen: Record<string, unknown> = {
    arc: (_: number, y: number, radius: number) => {
      if (radius === 5) hub = y;
    },
    fillText: (word: string, x: number, y: number) => {
      // A digit is about six tenths of its font size wide and three quarters high.
      const size = Number(/([\d.]+)px/.exec(String(pen.font))?.[1]);
      const half = (word.length * size * 0.62) / 2;
      const box = { left: x - half, right: x + half, top: y - size * 0.73, bottom: y };
      texts.push({ word, color: pen.fillStyle, hub, ...box });
    },
    measureText: () => ({ width: 0 }),
  };
  const canvas = {
    getContext: () =>
      new Proxy(pen, { get: (own, name) => own[String(name)] ?? (() => undefined) }),
    getBoundingClientRect: () => ({ width, height: 214 }),
  } as unknown as HTMLCanvasElement;
  const engine = new LiveEngine(new Proxy({}, { get: (_, name) => String(name) }) as EngineLabels);
  engine.dark = false;
  engine.colors = { '--n-red': RED };
  engine.setFeed({
    source: 'live',
    updatedAt: 5000,
    windowMillis: 5000,
    ruleSets: ['demo'],
    labels: {},
    samples: [],
    hottest: { used, ruleSetId: 'demo' },
    windows: [{ start: 0, millis: 5000, sets: { demo: { allowed, rejected } } }],
  });
  return {
    /** Attaching a canvas starts with new gauges at zero. */
    open(running: boolean) {
      texts = [];
      engine.setRunning(running);
      engine.attach('gauges', canvas);
    },
    resize() {
      texts = [];
      engine.resize('gauges');
    },
    run(frames: number, check: () => void) {
      const start = performance.now();
      for (let n = 1; n <= frames; n++) {
        texts = [];
        frame(start + n * 16);
        check();
      }
    },
    /** Five numbers of the scale, the value, its unit and the name of the gauge stand in this order. */
    read(name: string) {
      const at = texts.map(({ word }) => word).lastIndexOf(name);
      return { value: texts[at - 2], scale: texts.slice(at - 7, at - 2) };
    },
  };
}

describe('gauges', () => {
  afterEach(() => vi.unstubAllGlobals());

  it.each([10, 30, 60, 100])(
    'print %i percent rejected while the needle swings and stops at the end of its scale',
    (rejected) => {
      const dials = gauges({ allowed: 100 - rejected, rejected, used: rejected });
      const goals: Record<string, number> = {
        rejectRate: rejected,
        throughput: 20,
        hottest: rejected,
      };
      const before: Record<string, number> = { rejectRate: 0, throughput: 0, hottest: 0 };
      dials.open(true);
      dials.run(240, () => {
        for (const name of Object.keys(goals)) {
          const now = Number(dials.read(name).value.word);
          expect(now).toBeGreaterThanOrEqual(before[name]);
          expect(now).toBeLessThanOrEqual(goals[name]);
          before[name] = now;
        }
      });
      expect(before).toEqual(goals);
      // Without motion the first picture is also the last one.
      dials.open(false);
      for (const name of Object.keys(goals))
        expect(Number(dials.read(name).value.word)).toBe(goals[name]);
    }
  );

  it('round the value and not a number just below it', () => {
    const dials = gauges({ allowed: 150, rejected: 10, used: 95.5 });
    dials.open(true);
    dials.run(240, () => undefined);
    expect(dials.read('rejectRate').value.word).toBe('6.3');
    expect(dials.read('hottest').value.word).toBe('96');
    for (const [allowed, rejected, share] of [
      [13, 3, '18.8'],
      [57, 23, '28.8'],
    ] as const) {
      const exact = gauges({ allowed, rejected });
      exact.open(false);
      expect(exact.read('rejectRate').value.word).toBe(share);
    }
  });

  it.each([true, false])('are complete right after a new size, with motion %s', (running) => {
    const dials = gauges({ allowed: 40, rejected: 60 });
    dials.open(running);
    dials.resize();
    for (const name of ['throughput', 'rejectRate', 'hottest'])
      expect(dials.read(name).value).toBeDefined();
  });

  it.each([
    { allowed: 95, rejected: 5, used: 90, over: true },
    { allowed: 953, rejected: 47, used: 88, over: false },
  ])('are red for $rejected rejected and $used percent used: $over', ({ over, ...traffic }) => {
    const dials = gauges(traffic);
    const check = () => {
      for (const name of ['rejectRate', 'hottest'])
        expect(dials.read(name).value.color === RED).toBe(over);
      expect(dials.read('throughput').value.color).not.toBe(RED);
    };
    dials.open(true);
    dials.run(600, check);
    dials.open(false);
    check();
  });

  it.each([264, 300, 334, 390, 480, 540, 600, 700, 900])(
    'keep their value clear of the needle and the scale at canvas width %i',
    (width) => {
      const dials = gauges({ allowed: 40, rejected: 60, used: 100, width });
      dials.open(false);
      for (const name of ['throughput', 'rejectRate', 'hottest']) {
        const { value, scale } = dials.read(name);
        // At both ends of the scale the needle points down at an angle of 45 degrees.
        const room = value.top - value.hub - (value.right - value.left) / 2;
        expect(room).toBeGreaterThan(0);
        const covered = scale.filter(
          (mark) =>
            mark.right >= value.left &&
            mark.left <= value.right &&
            mark.bottom >= value.top &&
            mark.top <= value.bottom
        );
        expect(covered).toEqual([]);
        // The three lines below the value need 44 px of the canvas.
        expect(value.bottom + 44).toBeLessThan(214);
      }
    }
  );

  it.each([540, 600, 700, 900, 1100])(
    'leave the scale readable for rates of five and six digits at canvas width %i',
    (width) => {
      for (const rejected of [0, 54_440, 502_280]) {
        const dials = gauges({ allowed: 115_000, rejected, width });
        dials.open(false);
        const { value, scale } = dials.read('throughput');
        const covered = scale.filter(
          (mark) => mark.right >= value.left && mark.left <= value.right && mark.bottom >= value.top
        );
        expect(covered).toEqual([]);
      }
    }
  );
});
