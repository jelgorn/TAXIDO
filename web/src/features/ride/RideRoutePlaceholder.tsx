export function RideRoutePlaceholder() {
  return <section className="route-panel" aria-labelledby="route-heading">
    <div className="panel-topline"><h2 id="route-heading">Vaša trasa</h2><span className="small-label">Pripravujeme</span></div>
    <p id="route-help">Polia zatiaľ nie sú aktívne. Adresy ani polohu na tejto stránke nezbierame.</p>
    <fieldset disabled aria-describedby="route-help">
      <legend>Údaje o trase</legend>
      <div className="route-fields">
        <label htmlFor="pickup">Odkiaľ<input id="pickup" name="pickup" placeholder="Miesto vyzdvihnutia" /></label>
        <label htmlFor="stops">Medzizastávky<input id="stops" name="stops" placeholder="Priestor pre zastávky" /></label>
        <label htmlFor="dropoff">Kam<input id="dropoff" name="dropoff" placeholder="Cieľ vašej cesty" /></label>
      </div>
      <label htmlFor="vehicle-category">Kategória vozidla<select id="vehicle-category" name="vehicleCategory"><option>Výber pripravujeme</option></select></label>
      <button type="button" className="action price-button">Zistiť cenu <span aria-hidden="true">→</span></button>
    </fieldset>
    <p className="field-note">Cena aj potvrdenie objednávky budú dostupné po spustení.</p>
  </section>;
}
