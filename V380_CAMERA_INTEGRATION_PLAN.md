# CCTV Integration Foundation

## Current implementation
- Admin-only manual configuration screen for V380 Pro, Hikvision and generic ONVIF cameras.
- Stores only camera label, protocol, host, port and optional stream path in app-private SharedPreferences.
- Username and password fields are transient and are deliberately not persisted.
- No network probe, RTSP player, ONVIF discovery, snapshot capture or recording is implemented.
- The screen must not claim a camera is online until a real protocol handshake is implemented and verified.

## Before enabling camera connectivity
1. Obtain exact camera model, hardware revision and firmware version.
2. Confirm that the device officially supports ONVIF and/or RTSP; V380-branded products vary by model and firmware.
3. Verify supported stream profile, codec, authentication mode and port from the manufacturer's documentation.
4. Add encrypted credential storage backed by Android Keystore; never log credentials or full credential-bearing URLs.
5. Add network timeouts, certificate/authentication handling where applicable, cancellation and clear connection errors.
6. Test only on the actual camera and a controlled school network.
7. Restrict camera access to authorized Admin users and approved school areas. Define retention and access audit before recording or face analytics.

## Privacy and biometric boundary
CCTV connectivity does not grant permission to identify students. Face recognition remains disabled unless guardian consent, licensed embedding model, validation and manual review safeguards are separately completed.

## Implementation status update — 2026-12-10

The source now includes more than the original configuration-only foundation described above:
- Media3-based direct RTSP playback for compatible local camera streams.
- ONVIF WS-Discovery on the local network.
- ONVIF WS-Security authentication, media-profile lookup and RTSP URI retrieval for discovered HTTPS device endpoints.
- Camera preview credentials are transient and are not saved in camera preferences.
- HTTP-only ONVIF control endpoints and proprietary V380 Pro P2P/cloud login are not supported by this implementation.

The app still cannot assume that a V380 Pro-branded device exposes ONVIF or RTSP. The exact school camera model, hardware revision, firmware, LAN address, credentials and stream profile must be verified on the school's Wi-Fi. No physical camera/NVR test is claimed. If the device has no compatible local stream, keep the V380 Pro app as fallback or use a camera with documented ONVIF/RTSP support.

CCTV access does not authorize biometric identification. Face identity matching remains disabled pending a licensed and validated model, consent, retention controls and human review.
