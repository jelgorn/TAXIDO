import city from "./downtown.json";

type Point = [number, number];
type Project = (x: number, y: number, height?: number) => Point;
const [left, top, right, bottom] = city.bounds;

// Local map coordinates in metres (east, south). All layers share a single camera.
export function camera(degrees: number): Project {
  const c = Math.cos((degrees * Math.PI) / 180),
    s = Math.sin((degrees * Math.PI) / 180);
  const scale = Math.min(0.75, 950 / ((right - left) * c + (bottom - top) * Math.abs(s)));
  return (east, south, height = 0) => {
    const x = east - (left + right) / 2,
      y = south - (top + bottom) / 2;
    return [500 + scale * (x * c - y * s), 401 + scale * ((x * s + y * c) * 0.69 - height * 0.724)];
  };
}

function polygon(ctx: CanvasRenderingContext2D, points: Point[], color: string) {
  ctx.beginPath();
  for (const p of points) ctx.lineTo(...p);
  ctx.closePath();
  ctx.fillStyle = color;
  ctx.fill();
}

export function paintCity(ctx: CanvasRenderingContext2D, project: Project) {
  const points = (a: number[], start = 0, h = 0) => {
    const out: Point[] = [];
    for (let i = start; i < a.length; i += 2) out.push(project(a[i], a[i + 1], h));
    return out;
  };
  const boundary = [left, top, right, top, right, bottom, left, bottom];
  const base = points(boundary, 0, -24),
    land = points(boundary);
  ctx.clearRect(0, 0, 1000, 800);
  ctx.lineJoin = "round";
  ctx.lineCap = "round";
  ctx.shadowColor = "#12121745";
  ctx.shadowOffsetY = ctx.canvas.width * 0.014;
  ctx.shadowBlur = ctx.canvas.width * 0.022;
  polygon(ctx, base, "#aaaeb1");
  ctx.shadowColor = "transparent";
  for (let i = 0; i < 4; i++) {
    const j = (i + 1) % 4;
    polygon(ctx, [base[i], base[j], land[j], land[i]], i === 2 ? "#c3c6c8" : "#999da1");
  }
  polygon(ctx, land, "#e5e6e7");
  ctx.save();
  ctx.clip();
  polygon(ctx, points(city.water), "#b2c3cb");
  for (const a of city.parks) polygon(ctx, points(a), "#ccd5cd");
  ctx.beginPath();
  for (const a of city.paths) {
    ctx.moveTo(...project(a[0], a[1]));
    for (let i = 2; i < a.length; i += 2) ctx.lineTo(...project(a[i], a[i + 1]));
  }
  ctx.strokeStyle = "#fafafa";
  ctx.lineWidth = 1.35;
  ctx.stroke();
  const roads = city.roads.map((a) => ({ width: a[0] * 0.63, coords: points(a, 1) }));
  for (const border of [true, false]) {
    ctx.strokeStyle = border ? "#fafafa" : "#b3b7bc";
    for (const { coords, width } of roads) {
      ctx.beginPath();
      for (const p of coords) ctx.lineTo(...p);
      ctx.lineWidth = width + (border ? 2 : 0);
      ctx.stroke();
    }
  }
  for (const a of city.islands) polygon(ctx, points(a), "#e5e6e7");

  const blocks = city.buildings.map((a) => {
    const foot = points(a, 1);
    return {
      foot,
      roof: points(a, 1, a[0]),
      height: a[0],
      depth: foot.reduce((sum, p) => sum + p[1], 0) / foot.length,
    };
  });
  blocks.sort((a, b) => a.depth - b.depth);
  for (const { foot, height } of blocks) {
    polygon(
      ctx,
      foot.map(([x, y]) => [x + height * 0.24, y + height * 0.12]),
      "#30394029",
    );
  }
  ctx.restore();
  for (const { foot, roof, height } of blocks) {
    for (let i = 0; i < foot.length; i++) {
      const j = (i + 1) % foot.length;
      const dx = foot[j][0] - foot[i][0],
        dy = foot[j][1] - foot[i][1];
      if (dx >= 0) continue;
      const intensity = Math.round(175 - (30 * dy) / Math.hypot(dx, dy));
      polygon(
        ctx,
        [foot[i], foot[j], roof[j], roof[i]],
        `rgb(${intensity},${intensity + 3},${intensity + 7})`,
      );
      if (height >= 42 && -dx > 1) {
        ctx.beginPath();
        for (let y = 3; y < foot[i][1] - roof[i][1]; y += 3) {
          ctx.moveTo(roof[i][0], roof[i][1] + y);
          ctx.lineTo(roof[j][0], roof[j][1] + y);
        }
        ctx.lineWidth = 0.85;
        ctx.strokeStyle = "#ffffff70";
        ctx.stroke();
      }
    }
    polygon(ctx, roof, "#fdfdfd");
    ctx.strokeStyle = "#94999d85";
    ctx.lineWidth = 0.6;
    ctx.stroke();
  }
}

export function paintRoute(
  ctx: CanvasRenderingContext2D,
  project: Project,
  path: number[][],
  split: number,
  progress: number,
  small: boolean,
  labels: string[],
  phase?: number,
) {
  const lift = split * 111;
  const route = path.map(([x, y]): Point => {
    const p = project(x, y);
    return [p[0], p[1] - lift];
  });
  const ends = [route[0], route[route.length - 1]];
  function line(color: string, width: number, offset = 0) {
    ctx.beginPath();
    for (const [x, y] of route) ctx.lineTo(x, y + offset);
    ctx.strokeStyle = color;
    ctx.lineWidth = width;
    ctx.stroke();
  }
  ctx.lineJoin = "round";
  ctx.lineCap = "round";
  if (split > 0 && phase !== 0) {
    line("#11111145", 6, lift);
    ctx.setLineDash([4, 5]);
    ctx.strokeStyle = "#242424";
    ctx.lineWidth = 1.7;
    for (const [x, y] of ends) {
      ctx.beginPath();
      ctx.moveTo(x, y);
      ctx.lineTo(x, y + lift);
      ctx.stroke();
    }
    ctx.setLineDash([]);
  }
  if (phase !== 0) {
    if (phase === 1) {
      const distance = route
        .slice(1)
        .reduce((sum, [x, y], i) => sum + Math.hypot(x - route[i][0], y - route[i][1]), 0);
      ctx.setLineDash([distance * progress, distance + 1]);
    }
    const width = small ? 17 : 13;
    line("#ffffffcc", width + 3);
    line("#141414", width);
    line("#ffd200", width - 5);

    ctx.setLineDash([]);
  }
  // Advance by distance along the road, independently of vertex density and screen angle.
  if ((phase === undefined || phase === 4) && progress > 0 && progress < 1) {
    const lengths = path.slice(1).map(([x, y], i) => Math.hypot(x - path[i][0], y - path[i][1]));
    let distance = progress * lengths.reduce((sum, len) => sum + len, 0);
    for (const [i, length] of lengths.entries()) {
      if (distance > length) {
        distance -= length;
        continue;
      }
      const [x, y] = route[i],
        dx = route[i + 1][0] - x,
        dy = route[i + 1][1] - y;
      ctx.save();
      ctx.translate(x + (dx * distance) / length, y + (dy * distance) / length);
      ctx.rotate(Math.atan2(dy, dx));
      if (small) ctx.scale(1.3, 1.3);
      polygon(
        ctx,
        [
          [21, 0],
          [-15, -14],
          [-9, 0],
          [-15, 14],
        ],
        "#111",
      );
      ctx.strokeStyle = "#fff";
      ctx.lineWidth = 3.5;
      ctx.stroke();
      ctx.restore();
      break;
    }
  }
  for (const [i, [x, y]] of ends.entries()) {
    if (phase === 0 && i === 1) continue;
    ctx.save();
    ctx.translate(x, y);
    if (phase === 3 && !i && progress < 1) {
      ctx.beginPath();
      ctx.arc(0, 0, 14 + 40 * ((progress * 3) % 1), 0, 2 * Math.PI);
      ctx.strokeStyle = "#ffd200";
      ctx.lineWidth = 5;
      ctx.stroke();
    }
    if (small) ctx.scale(1.35, 1.35);
    ctx.beginPath();
    ctx.arc(0, 0, 11, 0, 2 * Math.PI);
    ctx.fillStyle = i ? "#ffd200" : "white";
    ctx.fill();
    ctx.lineWidth = 5;
    ctx.strokeStyle = "#131313";
    ctx.stroke();
    // Place Eurovea below its approach and Nivy above the main road, even on the return trip.
    const side = path[i ? path.length - 1 : 0][1] > 0 ? 1 : -1;
    const label = labels[i];
    ctx.font = "bold 26px Arial";
    const width = ctx.measureText(label).width + 67;
    ctx.beginPath();
    ctx.moveTo(0, side * 11);
    ctx.lineTo(0, side * 34);
    ctx.stroke();
    ctx.translate(-width / 2, side * 54);
    ctx.beginPath();
    ctx.roundRect(0, -25, width, 50, 24);
    ctx.fillStyle = "#151515";
    ctx.fill();
    ctx.lineWidth = 2;
    ctx.strokeStyle = "white";
    ctx.stroke();
    ctx.textAlign = "left";
    ctx.fillStyle = "#ffd200";
    ctx.fillText(i ? "B" : "A", 16, 9);
    ctx.fillStyle = "#fff";
    ctx.fillText(label, 46, 9);
    ctx.restore();
  }
}
