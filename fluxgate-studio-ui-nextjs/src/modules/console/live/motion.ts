'use client';

import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react';

import { type Motion } from './engine';

const KEY = 'studio-live-motion';
const MOTIONS: Motion[] = ['off', 'calm', 'lively'];
const listeners = new Set<() => void>();
let chosen: Motion | null = null;

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

function read(): Motion {
  if (chosen) return chosen;
  try {
    const value = window.localStorage.getItem(KEY) as Motion | null;
    return value && MOTIONS.includes(value) ? value : 'lively';
  } catch {
    return 'lively';
  }
}

/** The motion choice of the viewer for the Overview, lively unless they picked otherwise. */
export function useMotion(): [Motion, (next: Motion) => void] {
  const value = useSyncExternalStore(subscribe, read, () => 'lively' as Motion);
  const set = useCallback((next: Motion) => {
    chosen = next;
    try {
      window.localStorage.setItem(KEY, next);
    } catch {
      // Storage can be blocked, the choice then lasts for this page only.
    }
    listeners.forEach((listener) => listener());
  }, []);
  return [value, set];
}

function subscribeMedia(listener: () => void) {
  const media = window.matchMedia('(prefers-reduced-motion: reduce)');
  media.addEventListener('change', listener);
  return () => media.removeEventListener('change', listener);
}

/** True when the system asks for reduced motion. */
export function useReducedMotion(): boolean {
  return useSyncExternalStore(
    subscribeMedia,
    () => window.matchMedia('(prefers-reduced-motion: reduce)').matches,
    () => false
  );
}

function subscribeVisibility(listener: () => void) {
  document.addEventListener('visibilitychange', listener);
  return () => document.removeEventListener('visibilitychange', listener);
}

/** False while the browser tab is hidden. */
export function usePageVisible(): boolean {
  return useSyncExternalStore(
    subscribeVisibility,
    () => document.visibilityState !== 'hidden',
    () => true
  );
}

/** True while the element is at least partly inside the viewport. */
export function useOnScreen<T extends Element>(): [(node: T | null) => void, boolean] {
  const [node, setNode] = useState<T | null>(null);
  const [visible, setVisible] = useState(true);
  useEffect(() => {
    if (!node || typeof IntersectionObserver === 'undefined') return;
    const observer = new IntersectionObserver((entries) => {
      setVisible(entries[entries.length - 1].isIntersecting);
    });
    observer.observe(node);
    return () => observer.disconnect();
  }, [node]);
  return [setNode, visible];
}

/** Counts from the previous value to the new one, or jumps straight there when motion is off. */
export function useCountUp(target: number, animate: boolean, duration = 650): number {
  const [shown, setShown] = useState(target);
  const from = useRef(target);
  const current = useRef(target);
  useEffect(() => {
    if (!animate || !Number.isFinite(target)) {
      current.current = target;
      const frame = requestAnimationFrame(() => setShown(target));
      return () => cancelAnimationFrame(frame);
    }
    from.current = current.current;
    const start = performance.now();
    let frame = requestAnimationFrame(function step(now) {
      const t = Math.min(1, (now - start) / duration);
      const eased = 1 - Math.pow(1 - t, 3);
      const value = from.current + (target - from.current) * eased;
      current.current = value;
      setShown(value);
      if (t < 1) frame = requestAnimationFrame(step);
    });
    return () => cancelAnimationFrame(frame);
  }, [target, animate, duration]);
  return shown;
}

/**
 * Ids whose value grew since the previous render with a different signature, plus a generation that
 * changes on every flash so the row animation restarts.
 */
export function useFlash(rows: { id: string; value: number }[]): {
  ids: Set<string>;
  generation: number;
} {
  const signature = rows.map((row) => `${row.id}\u0000${row.value}`).join('\u0001');
  const [state, setState] = useState({ signature, ids: new Set<string>(), generation: 0 });
  if (state.signature !== signature) {
    const before = new Map(
      state.signature
        ? state.signature.split('\u0001').map((entry) => {
            const [id, value] = entry.split('\u0000');
            return [id, Number(value)] as const;
          })
        : []
    );
    const ids = new Set(
      rows
        .filter((row) => before.size > 0 && row.value > (before.get(row.id) ?? 0))
        .map((row) => row.id)
    );
    setState({
      signature,
      ids,
      generation: ids.size ? state.generation + 1 : state.generation,
    });
  }
  return { ids: state.ids, generation: state.generation };
}

const RANK = { ok: 0, warn: 1, bad: 2 } as const;

/** A generation that grows each time the severity rises, used to replay the threshold ring. */
export function useThresholdPulse(severity: 'ok' | 'warn' | 'bad' | null): number {
  const [state, setState] = useState({ severity, generation: 0 });
  if (state.severity !== severity) {
    const rose =
      state.severity !== null && severity !== null && RANK[severity] > RANK[state.severity];
    setState({ severity, generation: rose ? state.generation + 1 : state.generation });
  }
  return state.generation;
}
