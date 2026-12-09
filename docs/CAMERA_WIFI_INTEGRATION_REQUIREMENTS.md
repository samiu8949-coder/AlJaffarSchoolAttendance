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

## Router/network notes
- Confirm the camera's supported Wi-Fi band (2.4 GHz, 5 GHz, or both) from its label/manual; many low-cost cameras require 2.4 GHz.
- Ensure the phone and camera are on the same reachable LAN for local RTSP/ONVIF access.
- If remote access is needed, use a documented secure vendor/cloud integration or a properly secured VPN. Do not expose RTSP ports directly to the public internet.

## Information needed before implementing and testing a real connection
- Camera brand and exact model number.
- Camera app name/version (for example V380 or V380 Pro, if applicable).
- Whether camera settings show RTSP or ONVIF support, and the documented stream/profile details.
- Router model and whether the camera and phone can join the same Wi-Fi LAN.

**Current status:** This document records the required Wi-Fi-router integration behavior. It does not claim that a live camera stream or V380 connection has already been implemented or tested.
