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
