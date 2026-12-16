import { expect, type Locator } from "@playwright/test";

export async function expectAlignedProgress(progress: Locator, nodeSelector: string, vertical = false) {
  const measurements = await progress.locator("li").evaluateAll((items, { nodeSelector, vertical }) => {
    const nodes = items.map(item => item.querySelector(nodeSelector)!.getBoundingClientRect());
    const labels = items.flatMap(item => Array.from(item.querySelectorAll("b, small, .current-tag")).flatMap(label => {
      const range = document.createRange();
      range.selectNodeContents(label);
      return [...range.getClientRects()].filter(rect => rect.width > 1 && rect.height > 1);
    }));
    function segment(item: Element, pseudo: string) {
      const container = item.getBoundingClientRect();
      const css = getComputedStyle(item, pseudo);
      const x = container.x + parseFloat(css.left), y = container.y + parseFloat(css.top);
      return { x, y, right: x + parseFloat(css.width), bottom: y + parseFloat(css.height), background: css.backgroundColor };
    }
    return items.slice(0, -1).map((item, index) => {
      const start = nodes[index], end = nodes[index + 1];
      const first = segment(item, "::after");
      const last = vertical ? segment(items[index + 1], "::before") : first;
      const segments = vertical ? [first, last] : [first];
      return {
        startGap: vertical ? first.y - start.bottom : first.x - start.right,
        endGap: vertical ? end.y - last.bottom : end.x - last.right,
        centerDelta: vertical ? Math.max(Math.abs(first.x + 1 - start.x - start.width / 2),
          Math.abs(last.x + 1 - end.x - end.width / 2)) : Math.max(Math.abs(first.y + 1 - start.y - start.height / 2),
          Math.abs(first.y + 1 - end.y - end.height / 2)),
        continuity: !vertical || (Math.abs(last.y - first.bottom) < 1 && last.background === first.background),
        hits: segments.some(line => labels.some(label => label.left < line.right && label.right > line.x
          && label.top < line.bottom && label.bottom > line.y)),
      };
    });
  }, { nodeSelector, vertical });
  expect(measurements.length).toBeGreaterThan(0);
  for (const gap of measurements) {
    expect(gap.startGap).toBeCloseTo(5, 0);
    expect(gap.endGap).toBeCloseTo(5, 0);
    expect(gap.centerDelta).toBeLessThan(1);
    expect(gap.continuity).toBe(true);
    expect(gap.hits).toBe(false);
  }
}
