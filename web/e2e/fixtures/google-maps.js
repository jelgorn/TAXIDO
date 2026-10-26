/* global window, document, HTMLElement, customElements, Event, setTimeout, URL */
// Deliberate local API stub, NOT a Google renderer or geographic data source.
(() => {
  const calls = window.__googleCalls = { maps: [], fields: [], imports: [], disposed: 0 };
  class Events {
    listeners = new Map();
    addListener(name, callback) {
      const handlers = this.listeners.get(name) || new Set(); this.listeners.set(name, handlers); handlers.add(callback);
      return { remove: () => handlers.delete(callback) };
    }
    emit(name, event) { this.listeners.get(name)?.forEach(callback => callback(event)); }
  }
  const latLng = (lat, lng) => ({ lat: () => lat, lng: () => lng });
  class Bounds {
    points = [];
    extend(point) { this.points.push(point); return this; }
  }
  class GoogleMap extends Events {
    markers = new Set();
    zoom = 1;
    constructor(container, options) {
      if (window.__googleFailure === 'map') throw new Error('WebGL unavailable');
      super(); this.container = container; this.center = options.center; calls.maps.push(options);
      container.style.position = 'relative'; container.style.overflow = 'hidden';
      const surface = this.surface = document.createElement('div');
      surface.className = 'google-test-surface'; surface.tabIndex = 0;
      surface.setAttribute('role', 'application'); surface.setAttribute('aria-label', 'Lokálny Google API stub');
      surface.style.cssText = 'position:absolute;inset:0;background-color:#e5ebe8;background-image:linear-gradient(#b4c3bd 1px,transparent 1px),linear-gradient(90deg,#b4c3bd 1px,transparent 1px);background-size:48px 48px;touch-action:none;color:#15262d';
      const note = document.createElement('span'); note.textContent = 'GOOGLE API STUB · bez geografického podkladu';
      note.style.cssText = 'position:absolute;bottom:0;left:0;padding:12px;font:12px sans-serif;background:#f7f6f2;pointer-events:none'; surface.append(note); container.append(surface);
      surface.addEventListener('pointerdown', event => { this.start = { x: event.clientX, y: event.clientY }; surface.setPointerCapture(event.pointerId); });
      surface.addEventListener('pointerup', event => {
        if (!this.start) return;
        const dx = event.clientX - this.start.x, dy = event.clientY - this.start.y; this.start = null;
        if (Math.abs(dx) + Math.abs(dy) > 5) { this.center = { lat: this.center.lat + dy / 80, lng: this.center.lng - dx / 80 }; this.draw(); }
        else { const rect = surface.getBoundingClientRect(); this.emit('click', { latLng: this.unproject(event.clientX - rect.x, event.clientY - rect.y) }); }
      });
      for (const [name, delta] of [['Priblížiť mapu', 1.2], ['Oddialiť mapu', 0.8]]) {
        const button = document.createElement('button'); button.type = 'button'; button.textContent = delta > 1 ? '+' : '−'; button.setAttribute('aria-label', name);
        button.style.cssText = `position:absolute;right:10px;top:${delta > 1 ? 10 : 58}px;width:44px;height:44px;background:#f7f6f2;color:#15262d`;
        button.onclick = () => { this.zoom *= delta; this.draw(); }; container.append(button);
      }
      surface.addEventListener('keydown', event => {
        if (event.key.startsWith('Arrow')) { event.preventDefault(); this.center = { lat: this.center.lat + (event.key === 'ArrowUp' ? 0.1 : event.key === 'ArrowDown' ? -0.1 : 0), lng: this.center.lng + (event.key === 'ArrowRight' ? 0.1 : event.key === 'ArrowLeft' ? -0.1 : 0) }; this.draw(); }
      });
      setTimeout(() => { this.emit('mapcapabilities_changed'); this.emit('idle'); }, 0);
    }
    unproject(x, y) { return latLng(this.center.lat - (y - this.container.clientHeight / 2) / (80 * this.zoom), this.center.lng + (x - this.container.clientWidth / 2) / (60 * this.zoom)); }
    fitBounds(bounds) {
      const points = bounds.points || [{ lat: bounds.south, lng: bounds.west }, { lat: bounds.north, lng: bounds.east }];
      this.center = { lat: (Math.min(...points.map(p => p.lat)) + Math.max(...points.map(p => p.lat))) / 2, lng: (Math.min(...points.map(p => p.lng)) + Math.max(...points.map(p => p.lng))) / 2 };
      this.zoom = 1; this.draw();
    }
    draw() { this.markers.forEach(marker => marker.draw()); }
    getMapCapabilities() { return { isAdvancedMarkersAvailable: window.__googleFailure !== 'map-id' }; }
  }
  class AdvancedMarker extends HTMLElement {
    events = new Events();
    constructor(options) {
      super(); this.positionValue = options.position; this.map = options.map; this.tabIndex = 0; this.setAttribute('role', 'button');
      this.style.cssText = 'position:absolute;display:block;width:44px;height:44px;touch-action:none;cursor:grab';
      this.addEventListener('click', event => { event.stopPropagation(); this.dispatchEvent(new Event('gmp-click')); });
      this.addEventListener('pointerdown', event => { this.start = { x: event.clientX, y: event.clientY }; this.setPointerCapture(event.pointerId); });
      this.addEventListener('pointerup', event => {
        if (this.start && Math.abs(event.clientX - this.start.x) + Math.abs(event.clientY - this.start.y) > 5) {
          const rect = this.map.container.getBoundingClientRect(); this.events.emit('dragend', { latLng: this.map.unproject(event.clientX - rect.x, event.clientY - rect.y) });
        }
        this.start = null;
      });
      this.addEventListener('keydown', event => { if (event.key === 'Enter' || event.key === ' ') { event.preventDefault(); this.dispatchEvent(new Event('gmp-click')); } });
    }
    set map(value) { this.mapValue?.markers.delete(this); this.mapValue = value; if (value) { value.markers.add(this); value.container.append(this); this.draw(); } else { this.remove(); calls.disposed++; } }
    get map() { return this.mapValue; }
    set position(value) { this.positionValue = value; this.draw(); }
    get position() { return this.positionValue; }
    set title(value) { this.setAttribute('title', value); this.setAttribute('aria-label', value); }
    draw() {
      if (!this.map || !this.position) return;
      this.style.left = `${this.map.container.clientWidth / 2 + (this.position.lng - this.map.center.lng) * 60 * this.map.zoom - 22}px`;
      this.style.top = `${this.map.container.clientHeight / 2 - (this.position.lat - this.map.center.lat) * 80 * this.map.zoom - 22}px`;
    }
    addListener(name, callback) { return this.events.addListener(name, callback); }
  }
  customElements.define('test-google-advanced-marker', AdvancedMarker);
  class Autocomplete extends HTMLElement {
    constructor(options) {
      super(); this.options = options;
      const root = this.attachShadow({ mode: 'open', delegatesFocus: true });
      const style = document.createElement('style'); style.textContent = ':host{display:block}input{box-sizing:border-box;width:100%;min-height:44px;font:inherit;color:inherit;background:inherit;border:1px solid #77847f;border-radius:14px;padding:12px}'; root.append(style);
      const input = this.input = document.createElement('input'); input.placeholder = options.placeholder; input.setAttribute('aria-label', options.placeholder); root.append(input);
      input.addEventListener('keydown', event => {
        if (event.key !== 'Enter' || this.disabled) return;
        event.preventDefault(); const id = input.value; input.value = '';
        const selection = new Event('gmp-select'); selection.place = { id }; this.dispatchEvent(selection);
      });
    }
    set disabled(value) { this.input.disabled = value; }
    get disabled() { return this.input.disabled; }
  }
  customElements.define('gmp-basic-place-autocomplete', Autocomplete);
  class Place {
    constructor({ id }) { this.id = id; }
    async fetchFields(options) {
      calls.fields.push({ id: this.id, ...options });
      if (this.id === 'denied' || this.id === 'quota') throw new Error(this.id === 'quota' ? 'OVER_QUERY_LIMIT' : 'REQUEST_DENIED');
      if (this.id === 'slow') await new Promise(resolve => window.addEventListener('resolve-google-place', resolve, { once: true }));
      this.location = this.id === 'missing' ? null : this.id === 'invalid' ? latLng(NaN, 17) : latLng(this.id === 'slow' ? 49.123 : 48.123456789, 19.5);
      return { place: this };
    }
  }
  window.google.maps.importLibrary = async name => {
    calls.imports.push(name);
    if (name === 'maps') return { Map: GoogleMap };
    if (name === 'marker') return { AdvancedMarkerElement: AdvancedMarker };
    if (name === 'places') {
      if (window.__googleFailure === 'places') throw new Error('Places library unavailable');
      return { BasicPlaceAutocompleteElement: Autocomplete, Place };
    }
    throw new Error(`Unexpected library: ${name}`);
  };
  window.google.maps.LatLngBounds = Bounds;
  window.google.maps.event = { clearInstanceListeners: target => target.listeners.clear() };
  const callback = new URL(document.currentScript.src).searchParams.get('callback');
  callback.split('.').reduce((target, key) => target[key], window)();
})();
