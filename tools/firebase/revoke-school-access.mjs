#!/usr/bin/env node
/**
 * Revoke this user's Al Jaffar school cloud access.
 *
 * Run only from a trusted administrator workstation or Cloud Shell with
 * Firebase Admin SDK Application Default Credentials for the school project.
 *
 * Usage:
 *   FIREBASE_PROJECT_ID=aljaffarschoolattendance node tools/firebase/revoke-school-access.mjs <uid> [--disable-auth-user]
 */
import { applicationDefault, initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";

const [uid, option = ""] = process.argv.slice(2);
const projectId = process.env.FIREBASE_PROJECT_ID;

if (projectId !== "aljaffarschoolattendance") {
  throw new Error("Set FIREBASE_PROJECT_ID to aljaffarschoolattendance.");
}
if (!uid || uid.length > 128) {
  throw new Error("Provide the Firebase Authentication UID (maximum 128 characters).");
}
if (option && option !== "--disable-auth-user") {
  throw new Error("Unknown option. Use --disable-auth-user only when the Firebase account should also be disabled.");
}

initializeApp({ credential: applicationDefault(), projectId });
const auth = getAuth();
const user = await auth.getUser(uid);
const claims = { ...(user.customClaims ?? {}) };
for (const key of ["schoolId", "schoolIds", "role", "cloudSyncEnabled", "studentCloudSyncEnabled", "biometricSyncEnabled", "attendanceEnabled", "classIds"]) {
  delete claims[key];
}
await auth.setCustomUserClaims(uid, claims);
await auth.revokeRefreshTokens(uid);
if (option === "--disable-auth-user") {
  await auth.updateUser(uid, { disabled: true });
}
console.log(`Revoked Al Jaffar school claims for UID ${uid} in project ${projectId}.`);
if (option === "--disable-auth-user") console.log("Firebase Authentication account is disabled.");
console.log("Ask the user to sign out; existing ID tokens remain valid until their normal expiry.");
