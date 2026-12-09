# AL JAFFAR PUBLIC SCHOOL – Attendance App (Starter Source)

## یہ کیا ہے؟
یہ Android Studio کا ابتدائی قابلِ توسیع source project ہے۔ اس میں نیلا/سفید UI، Admin/Teacher login، طالب علم اور استاد کا بنیادی اندراج، روزانہ Present/Absent، اور بنیادی روزانہ counts شامل ہیں۔ ڈیٹا فی الحال اسی موبائل کے SQLite database میں محفوظ ہوتا ہے۔

## کھولنے کا طریقہ
1. ZIP extract کریں۔
2. Android Studio کھولیں اور `AlJaffarSchoolAttendance` فولڈر منتخب کریں۔
3. Gradle sync مکمل ہونے دیں۔
4. USB debugging آن کر کے Android فون لگائیں یا Emulator چلائیں۔
5. Run دبائیں۔

## ابتدائی لاگ اِن
- Admin username: `admin`
- Admin password: `admin123`
- Teacher: Admin پہلے Teachers tab میں teacher شامل کرے۔ Default username اس کا CNIC اور default password `1234` ہے۔
- یہ ابتدائی credentials production میں لازماً تبدیل کریں۔

## اہم حدود — یہ ابھی مکمل production system نہیں
- ابھی ڈیٹا local ہے؛ دوسرے موبائلز پر ہر سیکنڈ live sync کے لیے Firebase/Supabase backend، user accounts، security rules اور hosting configure کرنا ضروری ہے۔
- Face Scan UI کے لیے ہے؛ حقیقی شناختی face-recognition model اور ہر بچے کے consent کے ساتھ enrollment ابھی شامل نہیں۔ عام face detector صرف چہرہ ڈھونڈتا ہے، طالب علم کی شناخت نہیں کرتا۔
- V380 Pro کے تمام ماڈلز کے لیے ایک عمومی public API دستیاب نہیں۔ RTSP/ONVIF یا vendor-supported SDK اور ہر camera model کی تصدیق درکار ہے۔ Hikvision کے لیے بھی compatible model، ISAPI/RTSP access اور network setup چاہیے۔
- SMS/call کے لیے پاکستان میں SMS gateway/provider account، approved sender ID، balance اور والدین کی رضامندی درکار ہے۔
- Excel `.xlsx` import، تصاویر، password change، class-wise historical reports، late cutoff automation اور camera integration اگلے development modules ہیں۔

## Production سے پہلے ضروری
1. Admin اور ہر teacher کے الگ محفوظ accounts بنائیں؛ plaintext passwords استعمال نہ کریں۔
2. بچوں کی تصاویر/biometric templates encrypted رکھیں، access محدود کریں، والدین کی واضح اجازت لیں، اور non-biometric manual attendance متبادل رکھیں۔
3. Cloud database کی security rules، backups، audit logs اور offline conflict handling configure کریں۔
4. پہلے test data کے ساتھ pilot چلائیں؛ حقیقی طلبہ کا ڈیٹا تبھی شامل کریں جب سکیورٹی اور consent مکمل ہو۔

## Project structure
- `app/src/main/java/.../MainActivity.kt` — UI، login، SQLite data access اور screens
- `app/src/main/AndroidManifest.xml` — app declaration and permissions
- Gradle files — Android build configuration
