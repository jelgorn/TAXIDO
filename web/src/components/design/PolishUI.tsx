import { useId } from "react";

// Small sculpted illustrations share the same material, light and perspective.
export function SculptIcon({
  kind,
}: {
  kind: "card" | "cash" | "clock" | "shield" | "route";
}) {
  const id = useId().replace(/:/g, "");
  const fill = `url(#${id}-body)`;
  return (
    <svg className="sculpt-icon" viewBox="0 0 112 96" aria-hidden="true">
      <defs>
        <linearGradient id={`${id}-body`} x1="0" y1="0" x2="1" y2="1">
          <stop stopColor={kind === "cash" ? "#c6d8bb" : "#d5bfdc"} />
          <stop
            offset=".5"
            stopColor={kind === "cash" ? "#829e76" : "#96759f"}
          />
          <stop
            offset="1"
            stopColor={kind === "cash" ? "#526b48" : "#543d60"}
          />
        </linearGradient>
        <linearGradient id={`${id}-edge`} x1="0" y1="0" x2="0" y2="1">
          <stop stopColor="#fff" />
          <stop offset="1" stopColor="#dfd5e3" />
        </linearGradient>
        <filter
          id={`${id}-shadow`}
          x="-50%"
          y="-50%"
          width="200%"
          height="220%"
        >
          <feDropShadow
            dx="0"
            dy="7"
            stdDeviation="4"
            floodColor="#39253c"
            floodOpacity=".18"
          />
        </filter>
      </defs>
      <ellipse cx="57" cy="83" rx="35" ry="5" fill="#57425d" opacity=".08" />
      <g
        filter={`url(#${id}-shadow)`}
        transform="translate(9 3) rotate(-12 48 44)"
      >
        {kind === "card" ? (
          <>
            <rect x="9" y="26" width="80" height="49" rx="9" fill="#4f3959" />
            <rect
              x="7"
              y="21"
              width="80"
              height="49"
              rx="9"
              fill={fill}
              stroke="#e9deed"
              strokeWidth="1.2"
            />
            <rect
              x="8"
              y="32"
              width="78"
              height="10"
              fill="#3f304b"
              opacity=".8"
            />
            <rect x="19" y="48" width="14" height="10" rx="3" fill="#f1dbb1" />
            <path
              d="M49 57h13m6 0h7"
              stroke="#f5eafa"
              strokeWidth="3"
              strokeLinecap="round"
            />
          </>
        ) : kind === "cash" ? (
          <>
            <rect x="10" y="29" width="79" height="45" rx="7" fill="#506446" />
            <rect
              x="8"
              y="24"
              width="79"
              height="45"
              rx="7"
              fill={fill}
              stroke="#dce7d5"
            />
            <rect
              x="16"
              y="32"
              width="63"
              height="29"
              rx="4"
              fill="none"
              stroke="#dce8d5"
              strokeOpacity=".7"
            />
            <circle cx="47" cy="46" r="12" fill="#deead5" />
            <text
              x="47"
              y="52"
              textAnchor="middle"
              fill="#59734f"
              fontSize="18"
              fontWeight="700"
            >
              €
            </text>
            <ellipse cx="79" cy="73" rx="13" ry="5" fill="#ac8251" />
            <path d="M66 66v6q13 10 26 0v-6" fill="#c4a16b" />
            <ellipse
              cx="79"
              cy="66"
              rx="13"
              ry="6"
              fill="#eddbad"
              stroke="#fcf0d0"
            />
            <path d="M75 66h8" stroke="#b0915f" strokeWidth="2" />
          </>
        ) : kind === "clock" ? (
          <>
            <circle
              cx="48"
              cy="45"
              r="32"
              fill="#594260"
              transform="translate(3 5)"
            />
            <circle cx="48" cy="45" r="32" fill={fill} stroke="#e1cfe7" />
            <circle cx="48" cy="45" r="24" fill={`url(#${id}-edge)`} />
            <path
              d="M48 29v17l12 7"
              fill="none"
              stroke="#775b80"
              strokeWidth="4"
              strokeLinecap="round"
            />
            <circle cx="48" cy="45" r="3" fill="#775b80" />
          </>
        ) : kind === "shield" ? (
          <>
            <path
              d="M49 12 80 23v23c0 18-16 29-31 35C34 75 18 64 18 46V23Z"
              fill="#513c5b"
              transform="translate(3 4)"
            />
            <path
              d="M49 12 80 23v23c0 18-16 29-31 35C34 75 18 64 18 46V23Z"
              fill={fill}
              stroke="#e1cfe7"
            />
            <path
              d="m34 45 10 10 20-22"
              fill="none"
              stroke="#fff9ff"
              strokeWidth="7"
              strokeLinecap="round"
              strokeLinejoin="round"
            />
          </>
        ) : (
          <>
            <rect x="18" y="15" width="62" height="66" rx="12" fill="#58415f" />
            <rect
              x="15"
              y="10"
              width="62"
              height="66"
              rx="12"
              fill={`url(#${id}-edge)`}
              stroke="#fff"
            />
            <path
              d="M31 57V44q0-6 7-6h13q9 0 9-9"
              fill="none"
              stroke="#96739f"
              strokeWidth="5"
              strokeLinecap="round"
            />
            <circle cx="31" cy="59" r="7" fill={fill} />
            <path d="M61 18c-11 0-13 14 0 23 13-9 11-23 0-23" fill={fill} />
            <circle cx="61" cy="26" r="3" fill="#fff" />
          </>
        )}
      </g>
    </svg>
  );
}
const tripStates = [
  ["searching", "Hľadanie vodiča", "Objednávku sme prijali"],
  ["confirmed", "Vodič na ceste", "Martin príde približne o 2 min"],
  ["arrived", "Vodič je na mieste", "Môžete nastúpiť"],
  ["riding", "Prebieha jazda", "Smerujete do cieľa"],
  ["done", "Ste v cieli", "Jazda je dokončená"],
];
export function TripProgress({
  trip,
  onChange,
}: {
  trip: string;
  onChange: (s: string) => void;
}) {
  const current = tripStates.findIndex(([id]) => id === trip);
  return (
    <section className="trip-progress">
      <div className="progress-heading">
        <h2>Priebeh jazdy</h2>
        <span>Ukážka stavov · {current + 1}/5</span>
      </div>
      <ol>
        {tripStates.map(([id, label, description], i) => (
          <li
            key={id}
            className={
              i < current ? "passed" : i === current ? "now" : "upcoming"
            }
          >
            <button
              type="button"
              onClick={() => onChange(id)}
              aria-current={i === current ? "step" : undefined}
            >
              <span className="trip-node" aria-hidden="true">
                {i < current ? "✓" : i + 1}
              </span>
              <span>
                <b>{label}</b>
                <small>
                  {i === current
                    ? description
                    : i < current
                      ? "Hotovo"
                      : "Nasleduje"}
                </small>
              </span>
              {i === current && <span className="current-tag">Teraz</span>}
            </button>
          </li>
        ))}
      </ol>
    </section>
  );
}
