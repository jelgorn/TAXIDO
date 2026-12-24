import { useEffect, useRef, useState } from "react";
import {
  ArrowArcLeft,
  ArrowArcRight,
  Stack,
  MagnifyingGlassMinus,
  MagnifyingGlassPlus,
  ArrowCounterClockwise,
} from "@phosphor-icons/react";
import { camera, paintCity, paintRoute } from "./cityModel";
import { places, type Trip } from "./demo";

export function RouteModel({
  trip,
  path,
  compact = false,
  phase,
}: {
  trip: Trip;
  path: number[][];
  compact?: boolean;
  phase?: number;
}) {
  const [split, setSplit] = useState(false);
  const [angle, turn] = useState(15);
  const [zoom, setZoom] = useState(false);
  const [play, replay] = useState(0);
  const canvas = useRef<HTMLCanvasElement>(null);
  const drag = useRef({ x: 0, y: 0 });
  const offset = useRef({ x: 0, y: 0 });
  const from = places[trip.from].name,
    to = places[trip.to].name;
  const target = useRef({ angle, split, zoom, path, play, from, to, phase });
  const redraw = useRef(() => {});
  useEffect(() => {
    target.current = { angle, split, zoom, path, play, from, to, phase };
    redraw.current();
  }, [angle, split, zoom, path, play, from, to, phase]);

  useEffect(() => {
    const node = canvas.current!;
    const ctx = node.getContext("2d");
    const layer = document.createElement("canvas");
    const surface = layer.getContext("2d");
    if (!ctx || !surface) return;
    const motion = matchMedia("(prefers-reduced-motion: reduce)");
    const view = { ...target.current, progress: compact ? 1 : 0, depth: 0, size: 1 };
    let frame = 0,
      last = 0,
      visible = false,
      dirty = true;
    const draw = (now: number) => {
      frame = 0;
      const { angle, split, zoom, path, play, from, to, phase } = target.current;
      if (view.path !== path || view.play !== play || view.phase !== phase) {
        view.progress = compact ? 1 : 0;
        view.path = path;
        view.play = play;
        view.phase = phase;
      }
      const elapsed = last ? Math.min(50, now - last) : 16;
      last = now;
      const approach = (from: number, to: number, ms: number) =>
        motion.matches || Math.abs(from - to) < 0.002 ? to : to + (from - to) * Math.exp(-elapsed / ms);
      view.depth = approach(view.depth, Number(split), 140);
      view.size = approach(view.size, zoom ? 1.8 : 1, 90);
      view.progress =
        motion.matches || phase === 0 || phase === 2
          ? 1
          : Math.min(1, view.progress + elapsed / (phase === 1 ? 950 : 4800));
      const targetAngle = angle;
      const nextAngle = Math.round(approach(view.angle, targetAngle, 60) * 4) / 4;
      const rotation = nextAngle === view.angle ? targetAngle : nextAngle;
      const project = camera(rotation);
      if (dirty || view.angle !== rotation) {
        paintCity(surface, project);
        view.angle = rotation;
        dirty = false;
      }
      const scale = node.width / 1000;
      ctx.setTransform(scale, 0, 0, scale, 0, 0);
      ctx.clearRect(0, 0, 1000, 800);
      ctx.translate(500 + offset.current.x, 400 + offset.current.y + view.depth * 47);
      ctx.scale(view.size, view.size);
      ctx.translate(-500, -400);
      ctx.drawImage(layer, 0, 0, 1000, 800);
      paintRoute(
        ctx,
        project,
        path,
        view.depth,
        view.progress,
        node.clientWidth < 480 && !zoom,
        [from, to],
        phase,
      );
      if (
        view.angle !== targetAngle ||
        view.depth !== Number(split) ||
        view.progress < 1 ||
        view.size !== (zoom ? 1.8 : 1)
      )
        schedule();
    };
    function schedule() {
      if (visible && !frame) frame = requestAnimationFrame(draw);
    }
    const observer = new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting;
      schedule();
    });
    const resize = new ResizeObserver(([entry]) => {
      const scale = (Math.min(2, window.devicePixelRatio) * entry.contentRect.width) / 1000;
      node.width = Math.round(1000 * scale);
      node.height = Math.round(800 * scale);
      const detail = Math.max(0.85, scale);
      layer.width = Math.round(1000 * detail);
      layer.height = Math.round(800 * detail);
      surface.setTransform(detail, 0, 0, detail, 0, 0);
      dirty = true;
      schedule();
    });
    redraw.current = schedule;
    observer.observe(node);
    resize.observe(node);
    return () => {
      cancelAnimationFrame(frame);
      observer.disconnect();
      resize.disconnect();
    };
  }, [compact]);

  const rotate = (value: number) => turn(Math.min(40, Math.max(-15, Math.round(value))));
  const description = `A · ${from} → B · ${to}`;
  return (
    <div className={compact ? "route-model map" : "route-model"}>
      <canvas
        ref={canvas}
        width="1000"
        height="800"
        aria-label={description}
        role="img"
        data-zoom={zoom}
        data-phase={phase}
        onPointerDown={(e) => {
          e.currentTarget.setPointerCapture(e.pointerId);
          const ratio = 1000 / e.currentTarget.clientWidth;
          drag.current = {
            x: e.clientX * ratio - (zoom ? offset.current.x : angle * 9),
            y: e.clientY * ratio - offset.current.y,
          };
        }}
        onPointerMove={(e) => {
          if (!e.currentTarget.hasPointerCapture(e.pointerId)) return;
          const ratio = 1000 / e.currentTarget.clientWidth;
          const x = e.clientX * ratio - drag.current.x;
          if (!zoom) {
            rotate(x / 9);
            return;
          }
          offset.current = {
            x: Math.min(400, Math.max(-400, x)),
            y: Math.min(320, Math.max(-320, e.clientY * ratio - drag.current.y)),
          };
          redraw.current();
        }}
      />
      <div className="row model-tools">
        {!compact && (
          <>
            <button
              className="round"
              aria-label="Otočiť mapu doľava"
              disabled={angle <= -15}
              onClick={() => rotate(angle - 15)}
            >
              <ArrowArcLeft />
            </button>
            <button className="row layers" aria-pressed={split} onClick={() => setSplit(!split)}>
              <Stack />
              {split ? "Spojiť vrstvy" : "Rozložiť mapu"}
            </button>
            <button
              className="round"
              aria-label="Otočiť mapu doprava"
              disabled={angle >= 40}
              onClick={() => rotate(angle + 15)}
            >
              <ArrowArcRight />
            </button>
          </>
        )}
        <button
          className="round"
          aria-label={zoom ? "Oddialiť mapu" : "Priblížiť mapu"}
          onClick={() => {
            offset.current = { x: 0, y: 0 };
            setZoom(!zoom);
          }}
        >
          {zoom ? <MagnifyingGlassMinus /> : <MagnifyingGlassPlus />}
        </button>
        {!compact && (phase === undefined || phase === 4) && (
          <button
            className="round replay"
            aria-label="Prehrať trasu znova"
            onClick={() => {
              offset.current = { x: 0, y: 0 };
              setZoom(false);
              replay(play + 1);
            }}
          >
            <ArrowCounterClockwise />
          </button>
        )}
      </div>
      <div className="map-credit">
        <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noreferrer">
          © OpenStreetMap contributors
        </a>{" "}
        ·{" "}
        <a href="https://project-osrm.org/" target="_blank" rel="noreferrer">
          OSRM
        </a>
      </div>
    </div>
  );
}
