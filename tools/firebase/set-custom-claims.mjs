#!/usr/bin/env node
/**
 * Provision trusted school claims for an existing Firebase Authentication user.
 *
 * Run only from a trusted administrator workstation or Cloud Shell with
 * Firebase Admin SDK Application Default Credentials for the target project.
 * Never run this in the Android app or expose Admin credentials to clients.
 *
 * Usage:
 *   node set-custom-claims.mjs <uid> <schoolId> admin [flags]
 *   node set-custom-claims.mjs <uid> <schoolId> teacher <class1,class2> [flags]
 *   Add --branches=branch-code1,branch-code2 to grant isolated secondary branches.
 *
 * Flags (explicit opt-in; omitted flags preserve an existing claim and default
 * to false for a newly provisioned account):
 *   --enable-student-sync | --disable-student-sync
 *   --enable-biometric-sync | --disable-biometric-sync
 *   --enable-attendance | --disable-attendance (teacher only)
 */
import { applicationDefault, initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";

const args = process.argv.slice(2);
const [uid, schoolId, role] = args;
const rawClasses = role === "teacher" ? (args[3] ?? "") : "";
const optionArgs = args.slice(role === "teacher" ? 4 : 3);
const branchOptions = optionArgs.filter(value => value.startsWith("--branches="));
const branchOption = branchOptions[0] ?? null;
const branchIds = branchOption ? branchOption.slice("--branches=".length).split(",").map(value => value.trim()).filter(Boolean) : null;
const allowedFlags = new Set([
  "--enable-student-sync", "--disable-student-sync",
  "--enable-biometric-sync", "--disable-biometric-sync",
  "--enable-attendance", "--disable-attendance"
]);
const options = new Set(optionArgs.filter(value => !value.startsWith("--branches=")));
const projectId = process.env.FIREBASE_PROJECT_ID;

if (!projectId) throw new Error("Set FIREBASE_PROJECT_ID to the Firebase project ID.");
if (projectId !== "aljaffarschoolattendance") {
  throw new Error("Refusing to provision claims for an unexpected Firebase project.");
}
if (!uid || !schoolId || !["admin", "teacher"].includes(role)) {
  throw new Error("Usage: node set-custom-claims.mjs <uid> <schoolId> <admin|teacher> [classes] [flags]");
}
if (!/^[A-Za-z0-9_-]{3,64}$/.test(schoolId)) {
  throw new Error("schoolId must be 3-64 characters: letters, digits, underscore or hyphen.");
}
if (optionArgs.some(flag => !allowedFlags.has(flag) && !flag.startsWith("--branches="))) {
  throw new Error("Unknown claim flag. Check the documented --enable/--disable options.");
}
if (options.size !== optionArgs.filter(value => !value.startsWith("--branches=")).length || branchOptions.length > 1) throw new Error("Do not repeat claim flags.");
for (const [enable, disable] of [
  ["--enable-student-sync", "--disable-student-sync"],
  ["--enable-biometric-sync", "--disable-biometric-sync"],
  ["--enable-attendance", "--disable-attendance"]
]) {
  if (options.has(enable) && options.has(disable)) {
    throw new Error(`Choose either ${enable} or ${disable}, not both.`);
  }
}
if (branchOption && (!branchIds || branchIds.length === 0 || branchIds.length > 20 || new Set(branchIds).size !== branchIds.length || branchIds.some(id => !/^[a-z0-9_-]{2,24}$/.test(id) || (id !== "main" && (schoolId + "-" + id).length > 64)))) {
  throw new Error("--branches must contain 1-20 unique branch codes (2-24 lowercase letters/digits/_/-) whose derived tenant IDs do not exceed 64 characters.");
}
if (role === "admin" && rawClasses) {
  throw new Error("Do not pass class names for an admin account.");
}
if (role === "admin" && (options.has("--enable-attendance") || options.has("--disable-attendance"))) {
  throw new Error("The attendanceEnabled claim is teacher-only.");
}

const classIds = [...new Set(rawClasses.split(",").map(value => value.trim()).filter(Boolean))];
if (role === "teacher" && (
  classIds.length === 0 || classIds.length > 30 ||
  classIds.some(value => value.length > 80) ||
  classIds.reduce((total, value) => total + value.length, 0) > 500
)) {
  throw new Error("A teacher must have 1-30 classes; each class name must be 1-80 characters and total class-name length must not exceed 500 characters.");
}

initializeApp({ credential: applicationDefault(), projectId });
const auth = getAuth();
const user = await auth.getUser(uid);
const existing = user.customClaims ?? {};

function optedIn(enableFlag, disableFlag, existingValue) {
  if (options.has(enableFlag)) return true;
  if (options.has(disableFlag)) return false;
  return existingValue === true;
}

const nextClaims = {
  ...existing,
  schoolId,
  role,
  cloudSyncEnabled: true,
  studentCloudSyncEnabled: optedIn(
    "--enable-student-sync", "--disable-student-sync", existing.studentCloudSyncEnabled
  ),
  biometricSyncEnabled: optedIn(
    "--enable-biometric-sync", "--disable-biometric-sync", existing.biometricSyncEnabled
  )
};

if (branchIds) nextClaims.schoolIds = branchIds.map(id => id === "main" ? schoolId : schoolId + "-" + id);
else if (Array.isArray(existing.schoolIds)) nextClaims.schoolIds = existing.schoolIds;
else delete nextClaims.schoolIds;

if (role === "teacher") {
  nextClaims.classIds = classIds;
  nextClaims.attendanceEnabled = optedIn(
    "--enable-attendance", "--disable-attendance", existing.attendanceEnabled
  );
} else {
  delete nextClaims.classIds;
  delete nextClaims.attendanceEnabled;
}

if (Buffer.byteLength(JSON.stringify(nextClaims), "utf8") > 950) {
  throw new Error("The resulting custom claims exceed the safe 950-byte limit. Reduce assigned classes or secondary branches.");
}

await auth.setCustomUserClaims(uid, nextClaims);
console.log(`Updated trusted claims for UID ${uid} in project ${projectId}.`);
console.log(`Role: ${role}; schoolId: ${schoolId}; cloudSyncEnabled: true`);
if (nextClaims.schoolIds?.length) console.log(`Secondary branch tenants: ${nextClaims.schoolIds.join(", ")}`);
if (role === "teacher") console.log(`Assigned classes: ${classIds.join(", ")}`);
console.log(`Student roster sync: ${nextClaims.studentCloudSyncEnabled ? "enabled" : "disabled"}`);
console.log(`Biometric sync: ${nextClaims.biometricSyncEnabled ? "enabled" : "disabled"}`);
if (role === "teacher") console.log(`Teacher attendance bootstrap: ${nextClaims.attendanceEnabled ? "enabled" : "disabled"}`);
console.log("Ask the user to sign out and sign in again, or force-refresh their Firebase ID token.");
