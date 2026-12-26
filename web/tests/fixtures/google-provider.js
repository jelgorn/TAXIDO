/* global window, document, HTMLElement, customElements, Event, setTimeout, URL */
// Deterministic public-API fixture, never a real provider/geographic assertion.
(() => {
  const calls = window.__routeGoogle = { maps: 0, details: [], fields: [], markers: [], disposed: 0, listeners: 0, bounds: 0, widgetsRemoved: 0, centers: [], instances: [], libraries: [], polylines: [] };
  class Events {
    handlers = new Map();
    addListener(name, callback) {
      const set = this.handlers.get(name) || new Set(); this.handlers.set(name, set); set.add(callback); calls.listeners++;
      return { remove: () => { if (set.delete(callback)) calls.listeners--; } };
    }
    emit(name, event) { this.handlers.get(name)?.forEach(callback => callback(event)); }
  }
  class Bounds {
    points = [];
    extend(point) { this.points.push(point); return this; }
    getCenter() { return this.points[0]; }
  }
  class MapView extends Events {
    constructor(element, options) {
      super(); calls.maps++; calls.instances.push(this); this.center = options.center; this.element = element; this.options = options;
      if (window.__routeGoogleFailure === "map") throw Error("map unavailable");
      const content = document.createElement("div"); content.textContent = "GOOGLE API FIXTURE — bez geografického podkladu";
      if (element.closest(".pickup-map")) {
        content.textContent = "FIXTURE · bez geografického podkladu";
        content.style.cssText = "text-align:center;font:12px system-ui;padding:20px";
      }
      content.tabIndex = 0; element.append(content);
      if (window.__routeGoogleFailure !== "timeout") setTimeout(() => { this.emit("idle"); this.emit("tilesloaded"); this.emit("mapcapabilities_changed"); }, 0);
    }
    getMapCapabilities() { return { isAdvancedMarkersAvailable: window.__routeGoogleFailure !== "map-id" }; }
    fitBounds() { calls.bounds++; }
    getCenter() { return { lat: () => this.center.lat, lng: () => this.center.lng }; }
    setCenter(center) { this.center = center; calls.centers.push(center); }
    setZoom() {}
    setOptions(options) { this.options = { ...this.options, ...options }; if (options.center) this.center = options.center; }
  }
  class Marker extends HTMLElement {
    constructor(options) { super(); this.map = options.map; this.position = options.position; this.title = options.title; calls.markers.push(this); }
    set map(value) { if (this.mapValue && !value) calls.disposed++; this.mapValue = value;
      if (value?.element.closest(".pickup-map")) {
        this.style.cssText = "position:absolute;left:50%;top:50%;transform:translate(-50%,-100%)";
        value.element.append(this);
      }
    }
    get map() { return this.mapValue; }
  }
  customElements.define("fixture-route-marker", Marker);
  class Pin extends HTMLElement { constructor(options) { super(); this.options = options; this.textContent = options.glyphText; } }
  customElements.define("fixture-route-pin", Pin);
  class Autocomplete extends HTMLElement {
    static formAssociated = true;
    constructor(options) {
      super(); if (window.__routeGoogleFailure === "widget") throw Error("widget unavailable"); this.options = options;
      const root = this.attachShadow({ mode: "open", delegatesFocus: true });
      const input = this.input = document.createElement("input"); input.part.add("input"); input.setAttribute("aria-label", options.description.split(". ")[0]); input.placeholder = options.placeholder; input.style.cssText = "width:100%;box-sizing:border-box;font:inherit;min-height:44px;background:transparent;color:inherit;border:0;padding:0 12px;min-height:50px"; root.append(input);
      this.internals = this.attachInternals();
      this.setAttribute("name", options.name ?? "");
      // Only the evidence query exposes synthetic suggestions.
      const optionsList = document.createElement("div");
      optionsList.part.add("prediction-list");
      optionsList.setAttribute("role", "group");
      optionsList.setAttribute("aria-label", "Syntetické výsledky adries");
      optionsList.hidden = true;
      optionsList.style.cssText = "position:absolute;z-index:3;top:100%;left:0;right:0;padding:12px;background:Canvas;color:CanvasText;border:1px solid GrayText;border-radius:8px";
      const choice = document.createElement("button");
      choice.type = "button";
      choice.textContent = "Námestie SNP";
      choice.style.cssText = "display:block;font:inherit;font-weight:bold";
      const secondary = document.createElement("small");
      secondary.part.add("prediction-item-secondary-text");
      secondary.textContent = "Staré Mesto, Bratislava · syntetický výsledok";
      optionsList.append(choice, secondary);
      root.append(optionsList);
      const choose = id => {
        input.value = "";
        this.internals.setFormValue("");
        optionsList.hidden = true;
        optionsList.style.display = "none";
        const selected = new Event("gmp-select");
        selected.place = { id }; this.dispatchEvent(selected);
      };
      choice.addEventListener("click", () => choose("long"));
      input.addEventListener("input", () => {
        this.internals.setFormValue(input.value);
        optionsList.hidden = input.value !== "Námestie";
        optionsList.style.display = optionsList.hidden ? "none" : "block";
      });
      input.addEventListener("blur", event => {
        if (event.relatedTarget !== choice) { optionsList.hidden = true; optionsList.style.display = "none"; }
      });
      input.addEventListener("keydown", event => {
        if (event.key === "Escape") { optionsList.hidden = true; optionsList.style.display = "none"; }
        if (event.key !== "Enter" || this.disabled) return;
        event.preventDefault(); const id = input.value;
        if (!id) return;
        choose(id === "Námestie" ? "long" : id);
      });
    }
    get name() { return this.getAttribute("name"); }
    set value(value) { this.input.value = value; }
    get value() { return this.input.value; }
    set disabled(value) { this.input.disabled = value; }
    get disabled() { return this.input.disabled; }
    remove() { calls.widgetsRemoved++; super.remove(); }
  }
  customElements.define("gmp-basic-place-autocomplete", Autocomplete);
  class PlaceRequest extends HTMLElement {}
  class PlaceName extends HTMLElement {}
  class PlaceAddress extends HTMLElement {}
  class PlaceDetails extends HTMLElement {
    async connectedCallback() {
      const id = this.querySelector("gmp-place-details-place-request").place;
      calls.details.push(id);
      if (id === "quota" || id === "denied") { this.dispatchEvent(new Event("gmp-error")); return; }
      if (id === "slow") await new Promise(resolve => window.addEventListener("resolve-route-place", resolve, { once: true }));
      if (!this.isConnected) return;
      this.place = { id, location: id === "missing" ? null : { lat: () => id === "invalid" ? NaN : id === "destination" ? 48.2 : 48.123456789, lng: () => 17.1 } };
      this.querySelector("gmp-place-address").textContent = id === "long" ? "Námestie Slovenského národného povstania, historické centrum Bratislavy, Staré Mesto" : id === "destination" ? "Eurovea, Bratislava" : "Hodžovo námestie, Bratislava";
      this.dispatchEvent(new Event("gmp-load"));
    }
  }
  customElements.define("gmp-place-details-place-request", PlaceRequest);
  customElements.define("gmp-place-details-compact", PlaceDetails);
  customElements.define("gmp-place-name", PlaceName);
  customElements.define("gmp-place-address", PlaceAddress);
  class Place {
    constructor({ id }) { this.id = id; }
    async fetchFields(options) {
      calls.fields.push({ id: this.id, fields: options.fields });
      if (this.id === "quota" || this.id === "denied") throw Error("provider denied");
      if (this.id === "slow") await new Promise(resolve => window.addEventListener("resolve-route-place", resolve, { once: true }));
      return { place: { id: this.id, formattedAddress: "Hodžovo námestie, Bratislava", location: this.id === "missing" ? null : { lat: () => this.id === "invalid" ? NaN : this.id === "slow" ? 49.5 : 48.123456789, lng: () => 17.1 } } };
    }
  }
  window.google.maps.LatLngBounds = Bounds;
  window.google.maps.event = { clearInstanceListeners: target => {
    target.handlers?.forEach(set => { calls.listeners -= set.size; set.clear(); });
  } };
  window.google.maps.importLibrary = async name => {
    calls.libraries.push(name);
    if (name === "maps" && window.__routeGoogleFailure === "maps-library") throw Error("map library unavailable");
    if (name === "maps") return { Map: MapView, Polyline: class { constructor(options) { this.options = options; this.map = options.map; this.path = options.path; calls.polylines.push(this); } setMap(map) { this.map = map; } setOptions(options) { this.options = { ...this.options, ...options }; if ("map" in options) this.map = options.map; if (options.path) this.path = options.path; } } };
    if (name === "marker") return { AdvancedMarkerElement: Marker, PinElement: Pin };
    if (name === "places") { if (window.__routeGoogleFailure === "places") throw Error("places unavailable"); return { BasicPlaceAutocompleteElement: Autocomplete, PlaceDetailsCompactElement: PlaceDetails, PlaceDetailsPlaceRequestElement: PlaceRequest, PlaceNameElement: PlaceName, PlaceAddressElement: PlaceAddress, Place }; }
    throw Error("Unexpected library");
  };
  new URL(document.currentScript.src).searchParams.get("callback").split(".").reduce((value, key) => value[key], window)();
})();
