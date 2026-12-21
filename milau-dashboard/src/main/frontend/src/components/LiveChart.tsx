import { useEffect, useMemo, useRef, useState } from "react";
import { formatCompact, formatNumber } from "../format";
import type { Sample } from "../live";

// Waiting and running jobs over the last minutes, sampled while the page is open. Two step lines
// (the counts hold between samples), a legend, end labels, a crosshair with a tooltip, and a table view.

const SERIES = [
  { key: "enqueued", name: "Enqueued", color: "var(--series-1)" },
  { key: "processing", name: "Processing", color: "var(--series-2)" },
] as const;

const HEIGHT = 220;
const WINDOW_MS = 5 * 60_000;
const MARGIN = { top: 12, right: 96, bottom: 28, left: 48 };

/** A whole-number tick step (1, 2 or 5 times a power of ten) that splits {@code value} into about four parts. */
function niceStep(value: number): number {
  const raw = Math.max(1, value / 4);
  const magnitude = 10 ** Math.floor(Math.log10(raw));
  for (const factor of [1, 2, 5, 10]) {
    if (factor * magnitude >= raw) return Math.max(1, factor * magnitude);
  }
  return 10 * magnitude;
}

function timeLabel(ms: number, now: number): string {
  const seconds = Math.round((now - ms) / 1000);
  if (seconds < 5) return "now";
  if (seconds < 60) return `−${seconds} s`;
  const minutes = Math.floor(seconds / 60);
  const rest = seconds % 60;
  return rest < 5 ? `−${minutes} min` : `−${minutes}:${String(rest).padStart(2, "0")}`;
}

export function LiveChart({ samples }: { samples: Sample[] }) {
  const wrapper = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(640);
  const [hover, setHover] = useState<number | null>(null);
  const [table, setTable] = useState(false);

  useEffect(() => {
    const element = wrapper.current;
    if (!element) return;
    const observer = new ResizeObserver(([entry]) => entry && setWidth(Math.max(280, entry.contentRect.width)));
    observer.observe(element);
    return () => observer.disconnect();
  }, []);

  const plotWidth = width - MARGIN.left - MARGIN.right;
  const plotHeight = HEIGHT - MARGIN.top - MARGIN.bottom;
  const now = samples.at(-1)?.at ?? Date.now();
  // The axis spans what has been sampled, from one minute up to the five-minute window.
  const span = Math.min(WINDOW_MS, Math.max(60_000, now - (samples[0]?.at ?? now)));
  const start = now - span;
  const timeTicks = [0, 1, 2, 3, 4].map((i) => start + (span * i) / 4);
  const highest = Math.max(1, ...samples.map((s) => Math.max(s.enqueued, s.processing)));
  const step = niceStep(highest);
  const max = Math.ceil(highest / step) * step;
  const x = (ms: number) => MARGIN.left + ((ms - start) / (now - start || 1)) * plotWidth;
  const y = (value: number) => MARGIN.top + plotHeight - (value / max) * plotHeight;
  const ticks = Array.from({ length: max / step + 1 }, (_, i) => i * step);

  const paths = useMemo(
    () =>
      SERIES.map((series) => {
        let d = "";
        samples.forEach((sample, index) => {
          const px = x(Math.max(sample.at, start));
          const py = y(sample[series.key]);
          if (index === 0) d += `M${px},${py}`;
          else d += `H${px}V${py}`;
        });
        return d;
      }),
    [samples, width, max],
  );

  const last = samples.at(-1);
  const hovered = hover === null ? undefined : samples[hover];

  const onMove = (event: React.PointerEvent<SVGRectElement>) => {
    if (samples.length === 0) return;
    const box = event.currentTarget.getBoundingClientRect();
    const ms = start + ((event.clientX - box.left) / box.width) * (now - start);
    let best = 0;
    samples.forEach((sample, index) => {
      if (Math.abs(sample.at - ms) < Math.abs((samples[best]?.at ?? 0) - ms)) best = index;
    });
    setHover(best);
  };

  // End labels sit at each line's last value, pushed apart when the values are close.
  const endLabels = last
    ? SERIES.map((series) => ({ ...series, value: last[series.key], y: y(last[series.key]) })).sort((a, b) => a.y - b.y)
    : [];
  if (endLabels.length === 2 && endLabels[1]!.y - endLabels[0]!.y < 16) {
    const middle = (endLabels[0]!.y + endLabels[1]!.y) / 2;
    endLabels[0]!.y = middle - 8;
    endLabels[1]!.y = middle + 8;
  }

  return (
    <div className="chart" ref={wrapper}>
      <div className="chart-head">
        <ul className="legend" aria-label="Legend">
          {SERIES.map((series) => (
            <li key={series.key}>
              <span className="swatch" style={{ background: series.color }} />
              {series.name}
            </li>
          ))}
        </ul>
        <button type="button" className="link-button" onClick={() => setTable((t) => !t)} aria-pressed={table}>
          {table ? "Show chart" : "Show table"}
        </button>
      </div>
      {table ? (
        <div className="table-wrap chart-table">
          <table>
            <thead>
              <tr>
                <th>Time</th>
                <th className="number">Enqueued</th>
                <th className="number">Processing</th>
              </tr>
            </thead>
            <tbody>
              {[...samples].reverse().map((sample) => (
                <tr key={sample.at}>
                  <td>{new Date(sample.at).toLocaleTimeString()}</td>
                  <td className="number tabular">{formatNumber(sample.enqueued)}</td>
                  <td className="number tabular">{formatNumber(sample.processing)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : (
        <div className="chart-plot">
          <svg width={width} height={HEIGHT} role="img" aria-label="Enqueued and processing jobs over the last minutes">
            {ticks.map((tick) => (
              <g key={tick}>
                <line className="grid" x1={MARGIN.left} x2={MARGIN.left + plotWidth} y1={y(tick)} y2={y(tick)} />
                <text className="axis-label" x={MARGIN.left - 8} y={y(tick)} dy="0.32em" textAnchor="end">
                  {formatCompact(tick)}
                </text>
              </g>
            ))}
            <line className="baseline" x1={MARGIN.left} x2={MARGIN.left + plotWidth} y1={y(0)} y2={y(0)} />
            {timeTicks.map((ms) => (
              <text key={ms} className="axis-label" x={x(ms)} y={HEIGHT - 8} textAnchor="middle">
                {timeLabel(ms, now)}
              </text>
            ))}
            {SERIES.map((series, index) => (
              <path key={series.key} d={paths[index]} fill="none" stroke={series.color} strokeWidth={2} strokeLinejoin="round" strokeLinecap="round" />
            ))}
            {last &&
              SERIES.map((series) => (
                <circle key={series.key} cx={x(last.at)} cy={y(last[series.key])} r={4} fill={series.color} stroke="var(--surface)" strokeWidth={2} />
              ))}
            {endLabels.map((label) => (
              <text key={label.key} className="end-label" x={MARGIN.left + plotWidth + 10} y={label.y} dy="0.32em">
                {formatCompact(label.value)} {label.name.toLowerCase()}
              </text>
            ))}
            {hovered && (
              <g pointerEvents="none">
                <line className="crosshair" x1={x(hovered.at)} x2={x(hovered.at)} y1={MARGIN.top} y2={MARGIN.top + plotHeight} />
                {SERIES.map((series) => (
                  <circle key={series.key} cx={x(hovered.at)} cy={y(hovered[series.key])} r={4} fill={series.color} stroke="var(--surface)" strokeWidth={2} />
                ))}
              </g>
            )}
            <rect
              x={MARGIN.left}
              y={MARGIN.top}
              width={plotWidth}
              height={plotHeight}
              fill="transparent"
              onPointerMove={onMove}
              onPointerLeave={() => setHover(null)}
            />
          </svg>
          {hovered && (
            <div
              className="tooltip"
              style={{
                left: Math.min(x(hovered.at) + 12, width - 170),
                top: MARGIN.top,
              }}
            >
              <div className="tooltip-title">{new Date(hovered.at).toLocaleTimeString()}</div>
              {SERIES.map((series) => (
                <div key={series.key} className="tooltip-row">
                  <span className="swatch" style={{ background: series.color }} />
                  <span>{series.name}</span>
                  <span className="tabular">{formatNumber(hovered[series.key])}</span>
                </div>
              ))}
            </div>
          )}
          {samples.length < 2 && <p className="chart-note muted">Collecting samples while this page is open…</p>}
        </div>
      )}
    </div>
  );
}
