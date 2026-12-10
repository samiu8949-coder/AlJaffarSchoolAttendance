#!/usr/bin/env node
/**
 * Provision trusted school claims for an existing Firebase Authentication user.
 *
 * Run only from a trusted administrator workstation or Cloud Shell with
 * Firebase Admin SDK Application Default Credentials for the target project.
 * Never run this in the Android app or expose Admin credentials to clients.
 *
 * Usage:
 *   FIREBASE_PROJECT_ID=aljaffarschoolattendance node tools/firebase/set-custom-claims.mjs <uid> <schoolId> <admin|teacher> [class1,class2] [--enable-student-sync|--disable-student-sync]
 */
import { applicationDefault, initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";

const args = process.argv.slice(2);
const [uid, schoolId, role] = args;
let rawClasses = "";
let studentSyncOption = "";
if (role === "admin") {
  if ((args[3] ?? "").startsWith("--")) studentSyncOption = args[3];
  else {
    rawClasses = args[3] ?? "";
    studentSyncOption = args[4] ?? "";
  }
} else {
  rawClasses = args[3] ?? "";
  studentSyncOption = args[4] ?? "";
}
const projectId = process.env.FIREBASE_PROJECT_ID;

if (!projectId) {
  throw new Error("Set FIREBASE_PROJECT_ID to the Firebase project ID.");
}
if (projectId !== "aljaffarschoolattendance") {
  throw new Error("Refusing to provision claims for an unexpected Firebase project.");
}
if (!uid || !schoolId || !["admin", "teacher"].includes(role)) {
  throw new Error(
    "Usage: node tools/firebase/set-custom-claims.mjs <uid> <schoolId> <admin|teacher> [class1,class2] [--enable-student-sync|--disable-student-sync]"
  );
}
if (!/^[A-Za-z0-9_-]{3,64}$/.test(schoolId)) {
  throw new Error("schoolId must be 3-64 characters: letters, digits, underscore or hyphen.");
}

const classIds = [...new Set(rawClasses.split(",").map((value) => value.trim()).filter(Boolean))];
if (role === "teacher" && (
  classIds.length === 0 ||
  classIds.length > 30 ||
  classIds.some((value) => value.length > 80) ||
  classIds.reduce((total, value) => total + value.length, 0) > 500
)) {
  throw new Error("A teacher must have 1-30 classes; each class name must be 1-80 characters and total class-name length must not exceed 500 characters.");
}
if (role === "admin" && classIds.length > 0) {
  throw new Error("Do not pass class names for an admin account.");
}
if (studentSyncOption && !["--enable-student-sync", "--disable-student-sync"].includes(studentSyncOption)) {
  throw new Error("Unknown student sync option.");
}
if (studentSyncOption && role !== "admin") {
  throw new Error("Student directory mirroring can only be configured for an Admin account.");
}

initializeApp({
  credential: applicationDefault(),
  projectId,
});

const auth = getAuth();
const user = await auth.getUser(uid);
const existing = user.customClaims ?? {};
const nextClaims = {
  ...existing,
  schoolId,
  role,
  cloudSyncEnabled: true,
};

if (role === "teacher") {
  nextClaims.classIds = classIds;
} else {
  delete nextClaims.classIds;
}
// Fail closed: student directory mirroring is off unless explicitly enabled.
nextClaims.studentCloudSyncEnabled = studentSyncOption === "--enable-student-sync";

await auth.setCustomUserClaims(uid, nextClaims);
console.log(`Updated trusted claims for UID ${uid} in project ${projectId}.`);
console.log(`Role: ${role}; schoolId: ${schoolId}; cloudSyncEnabled: true`);
if (role === "teacher") console.log(`Assigned classes: ${classIds.join(", ")}`);
if (studentSyncOption) console.log(`Student directory mirroring: ${studentSyncOption === "--enable-student-sync" ? "enabled" : "disabled"}`);
console.log("Ask the user to sign out and sign in again, or force-refresh their Firebase ID token.");
