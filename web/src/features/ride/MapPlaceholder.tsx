export function MapPlaceholder() {
  return <section className="map-placeholder" aria-labelledby="map-heading">
    <div className="panel-topline"><h2 id="map-heading">Mapa</h2><span className="small-label">Pripravujeme</span></div>
    <div className="map-message"><span className="map-symbol" aria-hidden="true">↗</span><h3>Tu bude priestor<br />pre vašu cestu.</h3><p>Mapové zobrazenie doplníme spolu s výberom trasy.</p></div>
    <p className="map-note">Zatiaľ bez mapových podkladov a údajov o vozidlách.</p>
  </section>;
}
