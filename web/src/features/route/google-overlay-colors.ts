// The customer maps use the provider's existing light scheme, independently of page CSS.
export function readGoogleOverlayColors() {
  const styles = getComputedStyle(document.documentElement);
  const route = styles.getPropertyValue("--map-light-route").trim();
  const marker = styles.getPropertyValue("--map-light-marker").trim();
  const contrast = styles.getPropertyValue("--map-light-marker-contrast").trim();

  return {
    route,
    pin(inverted = false): google.maps.marker.PinElementOptions {
      const background = inverted ? contrast : marker;
      const foreground = inverted ? marker : contrast;
      return { background, borderColor: foreground, glyphColor: foreground };
    },
  };
}
