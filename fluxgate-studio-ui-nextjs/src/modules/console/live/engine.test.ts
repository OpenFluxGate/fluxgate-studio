import { describe, expect, it } from 'vitest';

import { topologyColumns } from './engine';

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
