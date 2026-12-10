# CCTV Integration — Current Scope and School Verification

## Implemented in the Android source
- Admin-only camera setup with multiple saved camera profiles.
- Direct Media3 RTSP playback for a compatible local stream URI.
- ONVIF WS-Discovery on the current Wi-Fi/LAN.
- ONVIF WS-Security authentication, media-profile lookup and RTSP URI retrieval for discovered HTTPS ONVIF endpoints.
- Camera preview credentials are entered for the session and are not persisted in camera preferences.
- Only RTSP and ONVIF are offered as supported workflows. HTTP-MJPEG playback is not implemented.

## Compatibility boundaries
- V380 Pro branding alone does not guarantee an RTSP or ONVIF endpoint. Exact hardware model, firmware, app/network mode and local stream settings determine compatibility.
- Proprietary V380 P2P/cloud login is not implemented.
- HTTP-only ONVIF control endpoints are blocked by the app's network security policy; HTTPS ONVIF endpoints are required for the implemented authenticated control flow.
- RTSP codecs, paths, authentication modes and ports vary by device. A successful TCP port probe is not proof of video playback.
- No physical school camera/NVR has been verified by this repository update.

## Required school-side acceptance
1. Record exact model, hardware revision and firmware.
2. Confirm ONVIF/RTSP support in the camera's official documentation or settings.
3. Put the test phone and camera on the same permitted school LAN/VLAN.
4. Test ONVIF discovery, authenticated profile lookup, returned RTSP URI and continuous playback.
5. Verify reconnect behavior, stream stability, codecs and authorized Admin access.
6. Keep the manufacturer's camera app as fallback if the camera exposes no compatible local stream.

CCTV connectivity does not authorize student identity recognition. Face matching remains disabled until a licensed model, guardian consent, child-age false-match/liveness validation, retention controls and human confirmation are completed.
