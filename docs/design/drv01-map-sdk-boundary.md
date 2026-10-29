# DRV-01 — Navigation SDK boundary and map-only gate

Driver remains pinned to `com.google.android.libraries.navigation:navigation:8.0.0`. There is no standalone Maps SDK,
Maps Compose or new Google dependency. The existing MN01 `GoogleNavigationViewport` and `GoogleDriverNavigationEngine`
remain unchanged, including their owner, Terms flow, lease, foreground-only cleanup and explicit route start.

Official sources reviewed 29 October 2026:

- [Navigation SDK overview](https://developers.google.com/maps/documentation/navigation/android-sdk/overview):
  Navigation SDK supplies map-layer functionality and replaces Maps SDK; both cannot be included in the same application.
- [NavigationView reference](https://developers.google.com/maps/documentation/navigation/android-sdk/reference/com/google/android/libraries/navigation/NavigationView):
  `setNavigationUiEnabled(false)` supports map-focused presentation. Disabling navigation UI does not stop existing guidance.
  `followMyLocation` can enable navigation UI again; it must not be reused blindly for Home.
- [Policies and attribution](https://developers.google.com/maps/documentation/navigation/android-sdk/policies):
  preserve Google Maps attribution, SDK Terms, independent-judgment/cost disclosure and unobscured safety UI.
- [Project setup](https://developers.google.com/maps/documentation/navigation/android-sdk/android-studio-setup):
  API/key/billing setup and avoiding transitive Maps SDK duplication remain provider gates.

The existing bridge forwards create/start/resume/pause/stop/destroy/configuration/save/trim-memory and intentionally does not
restore routing state. A future map-only adapter must forward the same lifecycle while staying isolated from the active MN01
owner. Merely disabling navigation UI is insufficient evidence of guidance cleanup or safe ownership transfer.

**API feasibility is documented; isolated map-only rendering/lifecycle/Terms/attribution/billing PoC is NOT VERIFIED.**
No Home SDK adapter is shipped on the strength of documentation alone. No `startGuidance`, map creation, `getNavigator`,
route request or Google call is made by Home. The APK instead shows neutral real text:

- missing Navigation API key: `MAP_NOT_CONFIGURED`;
- key present but unverified Home map-only capability: `MAP_UNAVAILABLE`.

This is a fallback, not a rendered map or static imitation of one. All status/actions work without it. Live key configuration,
explicit billing authorization, terms behavior, late map callbacks, memory/recreation, transition to/from active guidance,
attribution visibility at 200% text/landscape and provider safety review are required before enabling a future adapter.
**LIVE_GOOGLE_BLOCKED; D2B/D2-LIVE BLOCKED.** No new live provider calls in this slice.
