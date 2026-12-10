# AL JAFFAR PUBLIC SCHOOL — Attendance App

یہ Android attendance system ایک **offline-first** school application ہے۔ بنیادی attendance فون کے local SQLite database میں محفوظ رہتی ہے؛ انٹرنیٹ بند ہونے پر بھی manual attendance جاری رہ سکتی ہے۔

## موجودہ خصوصیات

- Admin اور Teacher login / role-based screens
- Students اور Teachers کا انتظام
- روزانہ Present، Late اور Absent attendance
- 9:00 AM default automatic absence cutoff؛ Admin اسے settings میں تبدیل کر سکتا ہے
- Attendance reports، date/class filters، monthly calendar اور audit history
- Student XLSX import with header mapping, duplicate/row validation and Admin confirmation
- Student اور class attendance Excel (.xlsx) exports اور CSV utilities
- Teacher permissions، password change اور password hashing
- Password-protected encrypted backup/restore with database and photo rollback
- Staff device پر cutoff notification
- Firebase cloud sync، trusted Admin/Teacher claims، teacher class-scoped access، shared attendance conflict review اور failed upload retry
- Compatible RTSP camera playback اور HTTPS ONVIF discovery/profile foundation

## Android Studio میں کھولنے کا طریقہ

1. Repository clone/download کریں۔
2. Android Studio میں nested `AlJaffarSchoolAttendance` folder کھولیں۔
3. Gradle sync مکمل ہونے دیں۔
4. اپنی Firebase configuration کو `app/google-services.json` میں رکھیں۔
5. Android device یا emulator پر debug build چلائیں۔

Windows build command:

```powershell
cd AlJaffarSchoolAttendance
.\\gradlew.bat testDebugUnitTest assembleDebug
```

## Firebase configuration اور security

- Android package: `com.aljaffar.attendance`
- Firebase project: `aljaffarschoolattendance`
- `google-services.json` کو Git میں commit نہ کریں۔
- Firebase Admin service-account key یا signing key کو app/repository/chat میں نہ رکھیں۔
- Firebase roles، school ID اور teacher class IDs صرف trusted Admin SDK environment سے custom claims کے طور پر set ہوں۔
- Deployment کے لیے repository root کی `firebase.json` استعمال کریں؛ یہی root `firestore.rules`, `firestore.indexes.json` اور `storage.rules` کو target کرتی ہے۔
- Rules/indexes deploy کرنے اور emulator/device authorization tests پاس ہونے تک cloud sync کو production-ready نہ سمجھیں۔
- Student directory cloud mirror الگ trusted opt-in claim سے بند (default off) رہتا ہے۔

تفصیلی ہدایات: `../FIREBASE_CLOUD_SYNC_SETUP.md`

## اہم حدود

- Debug APK کا کامیاب build Firebase project، real accounts یا physical devices کی کامیابی ثابت نہیں کرتا۔
- Face detection، face identity recognition نہیں ہے۔ Automatic face-based student identification فی الحال enabled نہیں؛ group-photo attendance staff کی manual review اور consent کے ساتھ ہے۔
- V380 Pro app ہونے سے RTSP/ONVIF support ثابت نہیں ہوتی۔ Exact camera model/firmware پر test ضروری ہے؛ proprietary V380 P2P integration شامل نہیں۔
- SMS فی الحال phone کا SMS composer کھولتا ہے؛ staff خود review اور send کرتا ہے۔ Automated SMS gateway/receipts شامل نہیں۔
- Backup/restore، database migrations، camera playback، notifications اور cloud multi-device flows کی school devices پر final acceptance testing باقی ہے۔
- یہ development/release-candidate project ہے؛ production استعمال سے پہلے `PROJECT_STATUS.md` کے release gates مکمل کریں۔

## Privacy

ابتدائی tests synthetic data سے کریں۔ والدین/سرپرست کی واضح اجازت، data minimization، retention/deletion policy اور access controls کے بغیر بچوں کی تصاویر یا biometric templates کو cloud پر upload نہ کریں۔ Manual attendance ہمیشہ دستیاب رکھیں۔
