export function BookingSteps({
  step,
  onStep,
  canContinue = true,
  compact = false,
}: {
  step: number;
  onStep: (n: number) => void;
  canContinue?: boolean;
  compact?: boolean;
}) {
  return (
    <div
      role="navigation"
      className={"journey-steps" + (compact ? " compact" : "")}
      aria-label={process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true" ? "Kroky výberu jazdy" : "Kroky objednávky"}
    >
      <ol>
        {["Trasa", "Výber jazdy", process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true" ? "Overenie ceny" : "Potvrdenie a platba"].map((label, i) => (
          <li
            key={label}
            className={
              i + 1 < step ? "is-complete" : i + 1 === step ? "is-current" : ""
            }
          >
            <button
              type="button"
              onClick={() => onStep(i + 1)}
              disabled={i === 2 && !canContinue}
              aria-current={i + 1 === step ? "step" : undefined}
            >
              <span className="journey-node" aria-hidden="true">
                {i + 1 < step ? (
                  <svg viewBox="0 0 24 24" fill="none">
                    <path
                      d="m6 12 4 4 8-9"
                      stroke="currentColor"
                      strokeWidth="2"
                      strokeLinecap="round"
                      strokeLinejoin="round"
                    />
                  </svg>
                ) : (
                  i + 1
                )}
              </span>
              <b>{label}</b>
              <span className="sr-only">
                {i + 1 < step
                  ? "Dokončené"
                  : i + 1 === step
                    ? "Aktuálny krok"
                    : "Nasledujúci krok"}
              </span>
            </button>
          </li>
        ))}
      </ol>
    </div>
  );
}
