export function RouteMap({ active = false }: { active?: boolean }) {
  return (
    <div className="map">
      <svg
        viewBox="0 0 780 590"
        preserveAspectRatio="xMidYMid slice"
        role="img"
        aria-label="Schematická ukážka trasy z Hodžovho námestia do Eurovey"
      >
        <rect width="780" height="590" fill="var(--map-land)" />
        <g fill="var(--map-park)">
          <path d="M20 44H167V176H49Z" />
          <path d="M565 53H755V197H612Z" />
          <path d="M299 235L433 242L413 320H288Z" />
          <path d="M14 395L147 409L128 506H21Z" />
        </g>
        <path
          d="M-40 540Q150 367 350 460T840 454"
          stroke="var(--map-water)"
          strokeWidth="85"
          fill="none"
        />
        <g stroke="var(--map-road)" fill="none" strokeWidth="18">
          <path d="M-20 226L258 105L806 221" />
          <path d="M152 -30L208 199L365 412L425 620" />
          <path d="M410 -20L375 195L539 425L714 620" />
          <path d="M-10 360L275 289L805 349" />
          <path d="M599 -30L544 174L795 277" />
          <path d="M-30 65L160 116L375 195L544 174" />
        </g>
        <g stroke="var(--map-road-boundary)" strokeWidth="3" fill="none">
          <path d="M0 275L249 189L501 274L780 281" />
          <path d="M294 0L270 113L275 289L304 369" />
          <path d="M674 0L630 193L654 330L681 413" />
          <path d="M74 0L100 142L144 324L189 422" />
          <path d="M0 151L133 168L208 199L375 195" />
        </g>
        <g fill="var(--map-label)" fontFamily="Manrope Variable,Arial" fontSize="12">
          <text x="270" y="73" letterSpacing="3">
            STARÉ MESTO
          </text>
          <text x="62" y="125">
            Bratislavský hrad
          </text>
          <text x="470" y="130">
            Námestie slobody
          </text>
          <text x="183" y="350">
            Historické centrum
          </text>
          <text x="525" y="290">
            Nivy
          </text>
          <text x="462" y="524" fill="var(--map-label)" letterSpacing="5">
            DUNAJ
          </text>
        </g>
        <path
          d="M260 150L272 214L360 253L438 257L498 337L588 349"
          stroke="var(--map-route-outline)"
          strokeWidth="12"
          fill="none"
          strokeLinejoin="round"
        />
        <path
          d="M260 150L272 214L360 253L438 257L498 337L588 349"
          stroke="var(--map-route)"
          strokeWidth="6"
          fill="none"
          strokeLinejoin="round"
        />
        <circle
          cx="260"
          cy="150"
          r="9"
          fill="var(--map-marker-contrast)"
          stroke="var(--map-route)"
          strokeWidth="5"
        />
        <rect
          x="580"
          y="341"
          width="16"
          height="16"
          rx="3"
          fill="var(--map-marker)"
          stroke="var(--map-route-outline)"
          strokeWidth="3"
        />
        <g className="map-stop-labels" fontFamily="Manrope Variable,Arial" fontSize="12" fontWeight="700">
          <rect x="174" y="102" width="173" height="30" rx="6" fill="var(--map-marker-contrast)" />
          <text x="190" y="122" fill="var(--map-marker)">
            Hodžovo námestie
          </text>
          <rect x="550" y="373" width="104" height="30" rx="6" fill="var(--map-marker-contrast)" />
          <text x="571" y="393" fill="var(--map-marker)">
            Eurovea
          </text>
        </g>
        {active && (
          <g transform="translate(288 188) rotate(25)">
            <rect
              width="38"
              height="20"
              rx="6"
              fill="var(--map-marker)"
              stroke="var(--map-route-outline)"
              strokeWidth="3"
            />
            <rect x="10" y="3" width="17" height="14" rx="3" fill="var(--map-marker-contrast)" />
          </g>
        )}
      </svg>
      <div className="map-summary">
        <div>
          <b>3,2 km</b>
          <span>Vzdialenosť</span>
        </div>
        <div>
          <b>12 min</b>
          <span>Odhad jazdy</span>
        </div>
        <div>
          <b>{active ? "2" : "3"} min</b>
          <span>Príchod vodiča</span>
        </div>
      </div>
      <span className="map-note">Schematická mapa · ukážková trasa</span>
    </div>
  );
}
