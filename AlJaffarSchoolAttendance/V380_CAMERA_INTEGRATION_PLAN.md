# V380 Pro camera integration plan

## Current decision
The school has a camera using the V380 Pro app, but its exact hardware model, chipset and firmware are unknown. Therefore the Android app must not assume that this camera exposes RTSP or ONVIF. The implementation target is a LAN-first adapter that can be enabled only after the actual device passes a stream test.

## What vendor/platform documentation says
- V380 platform networking documentation lists RTSP and ONVIF among supported protocols, but explicitly says ONVIF is supported only on Anyka and GM solution variants. It also notes some Anyka 2505 / GM 3505 firmware builds do not expose RTSP without a vendor firmware package.
- V380 support's ONVIF instructions say the ONVIF switch appears in the app only when the device firmware supports it: Settings > Advanced settings > ONVIF setting.
- V380 support's NVR guide recommends same LAN/gateway and ONVIF port 8899. Its manual guide lists H.264, TCP and optional /live/ch00_1 stream path.
- These are platform-family capabilities, not proof that this school's unknown camera supports them.

## School-side discovery checklist
1. Open V380 Pro app and open the camera's Settings > Advanced settings. Record whether an ONVIF setting is visible and enabled.
2. Open device information/about and record equipment/model ID, firmware/software version and UID. Do not post the UID, passwords or QR code publicly.
3. In the school router's connected-device list, find the camera's LAN IP and reserve that IP (DHCP reservation).
4. Keep camera and Android viewing device on the same trusted school LAN/VLAN for first test. Disable AP/client isolation for that trusted camera VLAN only; do not expose the camera directly to the public internet.
5. If ONVIF is available, test discovery with an ONVIF-compatible NVR/client. Vendor guidance commonly uses ONVIF port 8899; verify on this exact camera rather than hard-coding.
6. If RTSP is enabled, test the vendor-documented stream path with VLC on the same LAN. V380 vendor help identifies /live/ch00_1 as a main/master stream and /live/ch00_0 as a substream in its NVR troubleshooting guidance. The exact port, credentials and stream availability must be confirmed from the device.
7. Record codec (prefer H.264 for broad compatibility), resolution, frame rate, audio availability and whether the stream remains stable for at least 30 minutes.

## Planned app architecture after successful test
- Add Camera Settings for Admin only: display name, protocol (ONVIF discovery or manual RTSP), LAN host, port, stream path, username/password, enabled state.
- Store credentials encrypted using Android Keystore-backed encryption; never write credentials to source control, logs, analytics or plain preferences.
- Discover ONVIF devices on the local network where Android multicast/network restrictions permit. Use ONVIF only for discovery/device profile and obtain the media stream URI from the camera.
- Use an RTSP-capable playback component for the returned stream URI. Keep the stream LAN-only by default; do not relay video to Firebase/cloud.
- Keep the V380 Pro app as fallback if the camera is P2P/cloud-only or lacks compatible local protocols.
- Add explicit connection status, timeout, retry/backoff and manual camera removal.
- Do not run face recognition or attendance automation on camera footage until consent, accuracy, retention, human review and security controls are implemented. Manual attendance remains available.

## Compatibility outcomes
- ONVIF present + RTSP stream verified: integrate as ONVIF-discovered RTSP camera.
- ONVIF absent but RTSP verified: allow Admin manual RTSP setup.
- Both absent: no direct third-party live integration is supported by this app for this unit; use V380 Pro app or replace/upgrade with a model whose exact datasheet confirms ONVIF/RTSP.
- Avoid unofficial SD-card configuration hacks or firmware flashing. They can brick the camera, weaken security or be incompatible with this board/firmware.

## Sources reviewed
- V380 network protocol support and chipset/firmware caveats: https://v380.org/network-setting/
- V380 ONVIF toggle availability: https://v380.net/docs/other-questions/nvr-issues/onvif-function
- V380 official NVR setup: https://www.v380camera.com/en/article/how-to-add-cameras-to-nvr
- V380 official manual NVR connection parameters: https://www.v380camera.com/en/article/nvr-manual-connection-method
- V380 official NVR troubleshooting stream paths: https://www.v380camera.com/en/article/nvr-found-device-ip-but-failed-to-connect

## Status
Planning document only. No camera has been discovered or tested, and no live video integration is claimed.
