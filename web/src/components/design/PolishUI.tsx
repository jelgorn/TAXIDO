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
        <span>Ukážka stavov</span>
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
