# Wi-Fi CCTV Camera Integration Requirements

## School's camera/network setup
- The CCTV camera is a Wi-Fi camera and connects wirelessly to the school's Wi-Fi router.
- The Android attendance phone/tablet should connect to the same router/network when using local-network camera access.
- The camera and Android device must be able to communicate over the local network. Guest Wi-Fi isolation, VLAN separation, router client isolation, or firewall rules may prevent this.
- Prefer a stable DHCP reservation for the camera so its local IP address does not keep changing.
- Do not assume a camera IP address, username, password, port, stream URL, or protocol. Obtain these from the camera/router settings or the manufacturer.

## Integration behavior
1. Provide a camera setup screen to enter/select the camera's local IP/host, supported protocol, stream details (if required), and credentials securely.
2. Where supported by the exact camera model/firmware, use ONVIF discovery/profile information and/or the camera's documented RTSP stream.
3. If the camera is V380/V380 Pro or another vendor-specific model, verify whether that exact model and firmware expose RTSP/ONVIF or require an official SDK/API/cloud service. Do not assume V380 compatibility from the app name alone.
4. Test camera reachability and stream access on the same Wi-Fi network before enabling attendance use.
5. Show clear states: Not configured, Disconnected, Connecting, Connected, and Error. Provide a manual attendance fallback at all times.
6. Keep credentials protected; do not hard-code passwords, expose them in logs, or commit them to Git.
7. Do not automatically mark a student present merely because a camera stream is available or a face is detected. Identity matching requires a separately approved, licensed, validated recognition model, guardian consent, and an audited workflow. Until then, camera access is view/connection only and attendance remains manual.

## V380 Pro-specific integration notes
- The user confirmed that the camera is managed through the V380 Pro app.
- In V380 Pro, check the connected camera's Settings -> Advanced settings for an ONVIF setting. The ONVIF switch is shown only when the camera firmware supports it; do not assume every V380 Pro camera has this option.
- Check the V380 Pro device IP/network settings and reserve that IP in the router (or configure a stable address using the camera's supported settings).
- V380's support documentation describes LAN operation when the phone and camera are on the same local network, and advises disabling router AP/client isolation if LAN discovery or direct connection fails.
- V380-family protocol support varies by hardware solution and firmware. Official V380 networking guidance says only Anyka and GM solutions support ONVIF; some firmware variants have RTSP disabled. Therefore, discover and test the actual camera's ONVIF/RTSP capability instead of hard-coding a stream URL or port.
- If ONVIF is available, use ONVIF discovery to obtain device/media profiles and the stream URI. If only a documented RTSP endpoint is available, configure that endpoint after a successful stream test. Never assume a community-posted RTSP path works on this device.
- The app integration should support local-LAN connection first. V380 Pro app cloud/remote viewing does not automatically provide a documented third-party API for this Android app.

## Router/network notes
- Confirm the camera's supported Wi-Fi band (2.4 GHz, 5 GHz, or both) from its label/manual; many low-cost cameras require 2.4 GHz.
- Ensure the phone and camera are on the same reachable LAN for local RTSP/ONVIF access.
- If remote access is needed, use a documented secure vendor/cloud integration or a properly secured VPN. Do not expose RTSP ports directly to the public internet.

## Information needed before implementing and testing a real connection
- Camera brand and exact model number (still required; V380 Pro is the app name, not a unique camera model).
- Camera app: V380 Pro (confirmed by the user). Record its app version where available.
- Whether camera settings show RTSP or ONVIF support, and the documented stream/profile details.
- Router model and whether the camera and phone can join the same Wi-Fi LAN.

**Current status:** User confirmed V380 Pro as the camera app. This document records the Wi-Fi-router and V380 Pro integration requirements. It does not claim that a live camera stream or V380 connection has already been implemented or tested.

## Current implementation status — 2026-12-10

The Android source now includes Admin-only camera setup, Media3 direct RTSP playback for compatible local streams, ONVIF WS-Discovery, HTTPS ONVIF WS-Security authentication, media-profile lookup and RTSP URI retrieval. Preview credentials are transient and are not stored in camera preferences. Cleartext HTTP camera control and proprietary V380 Pro P2P/cloud login are not supported.

The exact V380 camera model and firmware have not been verified. Test the camera and Android device on the same trusted Wi-Fi/LAN, confirm whether ONVIF/RTSP is exposed, and verify actual playback before using the feature at school. A V380 Pro app connection alone does not prove third-party RTSP/ONVIF support. No physical camera/NVR test is claimed.

Face identity recognition is separate and remains disabled. Camera preview or face detection must never automatically mark attendance.
