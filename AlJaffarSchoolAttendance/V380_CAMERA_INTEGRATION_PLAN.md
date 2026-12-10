# V380 Pro Camera Integration — Current Status

## Device compatibility boundary

The school uses the V380 Pro app, but the exact camera model, hardware revision and firmware are not known. V380 Pro is an app/platform name, not a unique hardware model. The Android app must not assume that this particular camera exposes RTSP or ONVIF.

## Implemented in the Android source

- Admin-only camera configuration for supported local protocols.
- Direct RTSP playback through Media3 when a compatible local RTSP stream is available.
- ONVIF WS-Discovery on the current Wi-Fi/LAN.
- ONVIF WS-Security authentication, media-profile lookup and RTSP URI retrieval for discovered HTTPS ONVIF device endpoints.
- Preview username/password fields are transient and are not persisted in camera preferences.
- Cleartext HTTP camera control remains blocked by the app's network policy.
- Proprietary V380 Pro cloud/P2P login is not implemented.

## Verify the actual school camera

1. In V380 Pro, open Settings → Advanced settings and check whether an ONVIF option is present. Its presence depends on the camera firmware.
2. Check device information for exact model, hardware solution and firmware version. Do not share the UID, QR code or password publicly.
3. Find the camera's LAN IP in the router and reserve it with DHCP.
4. Connect the Android device and camera to the same trusted LAN. Guest Wi-Fi/client isolation or VLAN rules may block discovery.
5. If ONVIF is enabled, test discovery and media-profile retrieval on this exact device.
6. If RTSP is exposed, verify the actual stream URI, credentials, codec, resolution and stability with a trusted LAN client before entering it in the app.
7. Keep camera access LAN-only; do not expose RTSP ports to the public internet.

## Compatibility outcomes

- ONVIF + RTSP available and verified: use ONVIF discovery and the returned stream URI.
- RTSP only: use Admin manual RTSP configuration after a successful stream test.
- Neither protocol available: direct live viewing in this app is unsupported for this unit; keep using the V380 Pro app or select a camera with documented ONVIF/RTSP support.

## Privacy and attendance boundary

Camera connectivity does not authorize biometric identification. Face identity matching remains disabled pending a licensed and validated model, guardian consent, liveness/false-match evaluation and teacher confirmation. Manual attendance remains available.

## Status

The RTSP and HTTPS ONVIF source implementation exists, but **no physical school camera/NVR has been tested**. Exact model/firmware compatibility, credentials, stream stability and Wi-Fi behavior remain external acceptance tests.
