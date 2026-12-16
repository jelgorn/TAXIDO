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
    constructor(options) {
      super(); if (window.__routeGoogleFailure === "widget") throw Error("widget unavailable"); this.options = options;
      const root = this.attachShadow({ mode: "open", delegatesFocus: true });
      const input = this.input = document.createElement("input"); input.setAttribute("aria-label", options.description.split(". ")[0]); root.append(input);
      input.addEventListener("keydown", event => {
        if (event.key !== "Enter" || this.disabled) return;
        event.preventDefault(); const id = input.value;
        if (!id) return;
        input.value = "";
        const selected = new Event("gmp-select"); selected.place = { id }; this.dispatchEvent(selected);
      });
    }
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
      this.place = { id, location: id === "missing" ? null : { lat: () => id === "invalid" ? NaN : 48.123456789, lng: () => 17.1 } };
      this.querySelector("gmp-place-address").textContent = "Hodžovo námestie, Bratislava";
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
    if (name === "maps") return { Map: MapView, Polyline: class { constructor(options) { this.options = options; this.map = options.map; this.path = options.path; calls.polylines.push(this); } setMap(map) { this.map = map; } } };
    if (name === "marker") return { AdvancedMarkerElement: Marker, PinElement: Pin };
    if (name === "places") { if (window.__routeGoogleFailure === "places") throw Error("places unavailable"); return { BasicPlaceAutocompleteElement: Autocomplete, PlaceDetailsCompactElement: PlaceDetails, PlaceDetailsPlaceRequestElement: PlaceRequest, PlaceNameElement: PlaceName, PlaceAddressElement: PlaceAddress, Place }; }
    throw Error("Unexpected library");
  };
  new URL(document.currentScript.src).searchParams.get("callback").split(".").reduce((value, key) => value[key], window)();
})();
