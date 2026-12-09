# AL JAFFAR PUBLIC SCHOOL Attendance App

## Current status
This repository is an early Android starter/foundation, not a finished school-management product.
The current app includes local student/teacher records, basic attendance marking and a basic dashboard.
Firebase Authentication has been wired for the configured Admin email, but Firestore/Storage syncing,
role-based cloud authorization, face recognition, CCTV ingestion, SMS, Excel import/export and
complete attendance reports/history are NOT implemented or verified yet.

## Local setup
1. Open the nested `AlJaffarSchoolAttendance` project folder in Android Studio.
2. Put your own Firebase `google-services.json` in `app/google-services.json`.
3. Never commit `google-services.json`, signing keys, or `local.properties` to this public repository.
4. Build with `gradlew.bat assembleDebug` on Windows.
5. APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Firebase safety
The included Firestore and Storage rules intentionally deny all access. Do not loosen them for live
student data until authentication roles, teacher-to-class authorization, validation, audit logging,
and backup/recovery have been implemented and tested.

## CCTV compatibility plan
The intended generic integration is RTSP/ONVIF where the camera/NVR exposes a compatible stream/API.
Hikvision-specific ISAPI/RTSP and V380 vendor-specific support require model/firmware verification.
No camera brand or model can be guaranteed universally compatible. A camera connection test is required.

## Before production
- Implement and test Firestore data model and offline conflict handling.
- Replace local plaintext teacher passwords with secure authentication.
- Implement admin/teacher role enforcement on the server, not only in the UI.
- Implement student/teacher photo handling, consent and retention controls.
- Implement attendance history, reports, Excel import/export and SMS provider integration.
- Implement face matching only with explicit consent, encryption, strict access controls and manual fallback.
- Test on the school's actual phones, network, cameras and backup process.
