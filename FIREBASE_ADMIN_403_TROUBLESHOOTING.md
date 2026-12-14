# Firebase Admin claim provisioning — 403 troubleshooting

This runbook resolves the Google Cloud ADC error seen when running `set-custom-claims.mjs`, especially:

- `SERVICE_DISABLED`
- `identitytoolkit.googleapis.com requires a quota project`
- `API has not been used/enabled in project`
- HTTP 403 while the Firebase Admin SDK calls Authentication

Do this only in a trusted Cloud Shell or administrator workstation. The Google account must have permission to enable APIs and administer Firebase Authentication in project `aljaffarschoolattendance`. If it does not, a project Owner/Editor with Service Usage Admin permission must complete the API/quota steps.

## 1. Select the correct Google Cloud project

In Cloud Shell:

```bash
gcloud config set project aljaffarschoolattendance
gcloud config get-value project
```

The second command must print `aljaffarschoolattendance`.

## 2. Enable the Identity Toolkit API

```bash
gcloud services enable identitytoolkit.googleapis.com --project=aljaffarschoolattendance
```

If this command returns PERMISSION_DENIED, ask the Firebase/Google Cloud project Owner to enable the API. Do not try to work around this by changing the app's API key or weakening Firestore rules.

Verify:

```bash
gcloud services list --enabled --project=aljaffarschoolattendance --filter="name:identitytoolkit.googleapis.com"
```

## 3. Refresh Application Default Credentials and set the quota project

```bash
gcloud auth application-default login
gcloud auth application-default set-quota-project aljaffarschoolattendance
```

If the quota-project command is denied, the signed-in Google account needs permission to use the project for quota/billing attribution (commonly Service Usage Consumer). Ask the project Owner to grant the required project permission; do not paste credentials into ChatGPT.

## 4. Run the provisioning utility

From the repository root:

```bash
cd tools/firebase
npm install
export FIREBASE_PROJECT_ID=aljaffarschoolattendance
```

Get the Firebase Authentication **UID** from Firebase Console → Authentication → Users. Use the UID, not the email address.

Admin example (replace both placeholders with the school's actual values):

```bash
node set-custom-claims.mjs <admin-uid> <schoolId> admin --enable-student-sync --enable-biometric-sync
```

For an Admin authorized to manage secondary branches:

```bash
node set-custom-claims.mjs <admin-uid> <schoolId> admin --enable-student-sync --enable-biometric-sync --branches=north-campus,south-campus
```

Teacher example (class names must exactly match the app's student grade/class values):

```bash
node set-custom-claims.mjs <teacher-uid> <schoolId> teacher "Class 1,Class 2" --enable-student-sync --enable-biometric-sync --enable-attendance --branches=north-campus
```

After successful provisioning, sign out and sign in again on the phone (or refresh the Firebase ID token). Confirm the app shows the expected school/role and branch permissions.

## 5. Windows PowerShell equivalent

If running locally in PowerShell, set the environment variable as follows:

```powershell
$env:FIREBASE_PROJECT_ID = "aljaffarschoolattendance"
gcloud config set project aljaffarschoolattendance
gcloud services enable identitytoolkit.googleapis.com --project=aljaffarschoolattendance
gcloud auth application-default login
gcloud auth application-default set-quota-project aljaffarschoolattendance
node .\set-custom-claims.mjs <admin-uid> <schoolId> admin
```

Run the last command from the `tools/firebase` folder.

## Security and verification notes

- Never put a service-account private key, Admin SDK credentials, or release-signing key in the Android app, GitHub repository, or chat.
- Do not enable student or biometric sync until the school has approved the purpose, guardian consent, data retention/deletion and staff access.
- Successful custom-claim assignment does not deploy Firestore/Storage rules. Deploy the repository-root rules/indexes separately and verify the target project.
- After claims are issued, test with synthetic student records on two devices before using real school records.
