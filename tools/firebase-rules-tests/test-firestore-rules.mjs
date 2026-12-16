import { readFile } from "node:fs/promises";
import {
  initializeTestEnvironment,
  assertSucceeds,
  assertFails
} from "@firebase/rules-unit-testing";
import {
  collection,
  doc,
  deleteDoc,
  getDoc,
  getDocs,
  query,
  serverTimestamp,
  setDoc,
  updateDoc,
  where
} from "firebase/firestore";

const projectId = "demo-al-jaffar-attendance";
const rules = await readFile(new URL("../../firestore.rules", import.meta.url), "utf8");
const env = await initializeTestEnvironment({
  projectId,
  firestore: { rules }
});

const SCHOOL = "school-test";
const DAY = "2026-12-10";
const admin = env.authenticatedContext("admin-uid", {
  schoolId: SCHOOL, schoolIds: [SCHOOL + "-north"], role: "admin", cloudSyncEnabled: true
}).firestore();
const adminStudentSync = env.authenticatedContext("admin-student-sync", {
  schoolId: SCHOOL, role: "admin", cloudSyncEnabled: true,
  studentCloudSyncEnabled: true
}).firestore();
const branchAdmin = env.authenticatedContext("branch-admin", {
  schoolId: SCHOOL, schoolIds: [SCHOOL + "-north"], role: "admin", cloudSyncEnabled: true,
  studentCloudSyncEnabled: true, biometricSyncEnabled: true
}).firestore();
const teacherOne = env.authenticatedContext("teacher-one", {
  schoolId: SCHOOL, role: "teacher", cloudSyncEnabled: true,
  classIds: ["Class 1"]
}).firestore();
const teacherTwo = env.authenticatedContext("teacher-two", {
  schoolId: SCHOOL, role: "teacher", cloudSyncEnabled: true,
  classIds: ["Class 2"]
}).firestore();
const branchTeacher = env.authenticatedContext("branch-teacher", {
  schoolId: SCHOOL, schoolIds: [SCHOOL + "-north"], role: "teacher", cloudSyncEnabled: true,
  classIds: ["Class 1"]
}).firestore();
const otherSchoolAdmin = env.authenticatedContext("other-admin", {
  schoolId: "other-school", role: "admin", cloudSyncEnabled: true
}).firestore();
const anonymous = env.unauthenticatedContext().firestore();
const biometricAdmin = env.authenticatedContext("biometric-admin", {
  schoolId: SCHOOL, role: "admin", cloudSyncEnabled: true,
  biometricSyncEnabled: true
}).firestore();
const biometricTeacher = env.authenticatedContext("biometric-teacher", {
  schoolId: SCHOOL, role: "teacher", cloudSyncEnabled: true,
  studentCloudSyncEnabled: true, biometricSyncEnabled: true,
  classIds: ["Class 1"]
}).firestore();
const biometricTeacherOtherClass = env.authenticatedContext("biometric-teacher-two", {
  schoolId: SCHOOL, role: "teacher", cloudSyncEnabled: true,
  studentCloudSyncEnabled: true, biometricSyncEnabled: true,
  classIds: ["Class 2"]
}).firestore();


const checks = [];
async function check(name, action) {
  await action();
  checks.push(name);
  console.log("PASS " + name);
}

const attendance = (uid, className = "Class 1") => ({
  localStudentId: 1,
  registrationNumber: "AJ-001",
  studentName: "Synthetic Student",
  className,
  day: DAY,
  status: "Present",
  markedAt: "2026-12-10 08:30:00",
  updatedBy: uid,
  schemaVersion: 1
});

const conflict = (uid, className = "Class 1") => ({
  registrationNumber: "AJ-001",
  studentName: "Synthetic Student",
  className,
  day: DAY,
  versionOneStatus: "Present",
  versionOneMarkedAt: "2026-12-10 08:30:00",
  versionTwoStatus: "Absent",
  versionTwoMarkedAt: "2026-12-10 09:05:00",
  cloudUpdatedBy: "another-device",
  detectedAt: "2026-12-10 09:06:00",
  detectedBy: uid,
  state: "PENDING",
  resolution: "",
  resolvedAt: "",
  resolvedBy: "",
  schemaVersion: 1
});

try {
  await check("Admin and Teacher access is isolated to explicitly claimed branch tenant", async () => {
    await assertSucceeds(getDoc(doc(admin, "schools/" + SCHOOL + "-north/attendance/missing")));
    await assertFails(getDoc(doc(admin, "schools/" + SCHOOL + "-south/attendance/missing")));
    await assertSucceeds(setDoc(doc(branchTeacher, "schools/" + SCHOOL + "-north/attendance/BR-001_" + DAY), { ...attendance("branch-teacher"), registrationNumber: "BR-001", updatedBy: "branch-teacher" }));
    await assertFails(setDoc(doc(branchTeacher, "schools/" + SCHOOL + "-south/attendance/BR-002_" + DAY), { ...attendance("branch-teacher"), registrationNumber: "BR-002", updatedBy: "branch-teacher" }));
  });

  await check("Unauthenticated users cannot read school attendance", async () => {
    await assertFails(getDoc(doc(anonymous, `schools/${SCHOOL}/attendance/AJ-001_${DAY}`)));
  });

  await check("Admin from another school cannot read this school's attendance", async () => {
    await assertFails(getDoc(doc(otherSchoolAdmin, `schools/${SCHOOL}/attendance/AJ-001_${DAY}`)));
  });

  await check("Admin can create a valid attendance record", async () => {
    await assertSucceeds(setDoc(
      doc(admin, `schools/${SCHOOL}/attendance/AJ-001_${DAY}`),
      attendance("admin-uid")
    ));
  });

  await check("Assigned teacher can create attendance for own class", async () => {
    await assertSucceeds(setDoc(
      doc(teacherOne, `schools/${SCHOOL}/attendance/AJ-002_${DAY}`),
      { ...attendance("teacher-one"), registrationNumber: "AJ-002" }
    ));
  });

  await check("Teacher cannot write attendance for an unassigned class", async () => {
    await assertFails(setDoc(
      doc(teacherOne, `schools/${SCHOOL}/attendance/AJ-003_${DAY}`),
      { ...attendance("teacher-one", "Class 2"), registrationNumber: "AJ-003" }
    ));
  });

  await check("Teacher cannot write attendance into another school", async () => {
    await assertFails(setDoc(
      doc(teacherOne, `schools/other-school/attendance/AJ-004_${DAY}`),
      { ...attendance("teacher-one"), registrationNumber: "AJ-004" }
    ));
  });

  await check("Admin without student mirror opt-in cannot create student directory records", async () => {
    await assertFails(setDoc(doc(admin, `schools/${SCHOOL}/students/student-AJ-010`), {
      localId: 10, registrationNumber: "AJ-010", name: "Synthetic Student",
      className: "Class 1", updatedBy: "admin-uid", schemaVersion: 1
    }));
  });

  await check("Admin with explicit student mirror opt-in can create a valid student record", async () => {
    await assertSucceeds(setDoc(doc(adminStudentSync, `schools/${SCHOOL}/students/student-AJ-010`), {
      localId: 10, registrationNumber: "AJ-010", name: "Synthetic Student",
      className: "Class 1", updatedBy: "admin-student-sync", schemaVersion: 1
    }));
  });

  await check("Admin without student mirror opt-in cannot update student directory records", async () => {
    await assertFails(updateDoc(doc(admin, `schools/${SCHOOL}/students/student-AJ-010`), {
      name: "Unexpected Update", updatedBy: "admin-uid"
    }));
  });

  await check("Teacher can read assigned-class student only", async () => {
    await assertSucceeds(getDoc(doc(teacherOne, `schools/${SCHOOL}/students/student-AJ-010`)));
    await assertFails(getDoc(doc(teacherTwo, `schools/${SCHOOL}/students/student-AJ-010`)));
  });

  await check("Admin can create a minimized teacher profile", async () => {
    await assertSucceeds(setDoc(doc(admin, `schools/${SCHOOL}/teacherProfiles/teacher-one`), {
      teacherUid: "teacher-one", name: "Synthetic Teacher", qualification: "B.Ed",
      className: "Class 1", updatedBy: "admin-uid",
      updatedAt: serverTimestamp(), schemaVersion: 1
    }));
  });

  await check("Teacher can read own profile but not another teacher profile", async () => {
    await assertSucceeds(getDoc(doc(teacherOne, `schools/${SCHOOL}/teacherProfiles/teacher-one`)));
    await assertFails(getDoc(doc(teacherOne, `schools/${SCHOOL}/teacherProfiles/teacher-two`)));
    await assertFails(getDocs(collection(teacherOne, `schools/${SCHOOL}/teacherProfiles`)));
  });

  await check("Teacher cannot delete a cloud profile, but Admin can clean up an unlinked profile", async () => {
    const profile = doc(teacherOne, `schools/${SCHOOL}/teacherProfiles/teacher-one`);
    await assertFails(deleteDoc(profile));
    await assertSucceeds(deleteDoc(doc(admin, `schools/${SCHOOL}/teacherProfiles/teacher-one`)));
  });

  await check("Branch Admin syncs teacher permissions and each Teacher reads only own flags", async () => {
    const permissions = doc(admin, "schools/" + SCHOOL + "/teacherPermissions/teacher-one");
    await assertSucceeds(setDoc(permissions, {
      teacherUid: "teacher-one", attendance: true, students: false, reports: true,
      sms: false, teacherManage: false, updatedBy: "admin-uid",
      updatedAt: serverTimestamp(), schemaVersion: 1
    }));
    await assertSucceeds(getDoc(doc(teacherOne, "schools/" + SCHOOL + "/teacherPermissions/teacher-one")));
    await assertFails(getDoc(doc(teacherOne, "schools/" + SCHOOL + "/teacherPermissions/teacher-two")));
    await assertFails(setDoc(doc(teacherOne, "schools/" + SCHOOL + "/teacherPermissions/teacher-two"), {
      teacherUid: "teacher-two", attendance: true, students: false, reports: false,
      sms: false, teacherManage: false, updatedBy: "teacher-one",
      updatedAt: serverTimestamp(), schemaVersion: 1
    }));
    await assertFails(getDoc(doc(branchTeacher, "schools/" + SCHOOL + "/teacherPermissions/teacher-one")));
  });

  const conflictId = "conflict_" + "a".repeat(64);
  await check("Assigned teacher can read a missing deterministic conflict ID before create", async () => {
    await assertSucceeds(getDoc(doc(teacherOne, `schools/${SCHOOL}/attendanceConflicts/${conflictId}`)));
  });

  await check("Assigned teacher can publish a valid shared attendance conflict", async () => {
    await assertSucceeds(setDoc(
      doc(teacherOne, `schools/${SCHOOL}/attendanceConflicts/${conflictId}`),
      conflict("teacher-one")
    ));
  });

  await check("Assigned teacher can read and list only own-class conflicts", async () => {
    await assertSucceeds(getDoc(doc(teacherOne, `schools/${SCHOOL}/attendanceConflicts/${conflictId}`)));
    await assertSucceeds(getDocs(query(
      collection(teacherOne, `schools/${SCHOOL}/attendanceConflicts`),
      where("className", "==", "Class 1")
    )));
    await assertFails(getDoc(doc(teacherTwo, `schools/${SCHOOL}/attendanceConflicts/${conflictId}`)));
  });

  await check("Teacher can resolve an assigned-class conflict once", async () => {
    await assertSucceeds(updateDoc(
      doc(teacherOne, `schools/${SCHOOL}/attendanceConflicts/${conflictId}`),
      { state: "RESOLVED", resolution: "VERSION_1",
        resolvedBy: "teacher-one", resolvedAt: serverTimestamp() }
    ));
    await assertFails(updateDoc(
      doc(teacherOne, `schools/${SCHOOL}/attendanceConflicts/${conflictId}`),
      { state: "RESOLVED", resolution: "VERSION_2",
        resolvedBy: "teacher-one", resolvedAt: serverTimestamp() }
    ));
  });

  const wrongClassConflictId = "conflict_" + "b".repeat(64);
  await env.withSecurityRulesDisabled(async context => {
    await setDoc(doc(context.firestore(), `schools/${SCHOOL}/attendanceConflicts/${wrongClassConflictId}`),
      conflict("admin-uid", "Class 2"));
  });

  await check("Admin can read school-wide conflict while other-class teacher is denied", async () => {
    await assertSucceeds(getDoc(doc(admin, `schools/${SCHOOL}/attendanceConflicts/${wrongClassConflictId}`)));
    await assertFails(getDoc(doc(teacherOne, `schools/${SCHOOL}/attendanceConflicts/${wrongClassConflictId}`)));
  });

  await check("Only the authenticated actor can append audit entries; entries are immutable", async () => {
    const auditRef = doc(teacherOne, `schools/${SCHOOL}/auditLogs/test-log`);
    await assertSucceeds(setDoc(auditRef, {
      actorUid: "teacher-one", action: "ATTENDANCE_MARKED",
      entityType: "attendance", entityId: "AJ-002_" + DAY,
      createdAt: serverTimestamp(), details: {}
    }));
    await assertFails(updateDoc(auditRef, { action: "TAMPERED" }));
  });


  await check("Only opted-in biometric Admin can publish the central recognition policy", async () => {
    await assertSucceeds(setDoc(doc(biometricAdmin, `schools/${SCHOOL}/biometricPolicy/current`), {
      faceRecognitionEnabled: true, updatedBy: "biometric-admin",
      updatedAt: serverTimestamp(), schemaVersion: 1
    }));
    await assertSucceeds(getDoc(doc(biometricTeacher, `schools/${SCHOOL}/biometricPolicy/current`)));
    await assertFails(setDoc(doc(admin, `schools/${SCHOOL}/biometricPolicy/current`), {
      faceRecognitionEnabled: false, updatedBy: "admin-uid",
      updatedAt: serverTimestamp(), schemaVersion: 1
    }));
    await assertFails(setDoc(doc(biometricTeacher, `schools/${SCHOOL}/biometricPolicy/other`), {
      faceRecognitionEnabled: true, updatedBy: "biometric-teacher",
      updatedAt: serverTimestamp(), schemaVersion: 1
    }));
  });

  const consentRef = doc(biometricAdmin, `schools/${SCHOOL}/faceConsents/consent-AJ-100`);
  await check("Guardian consent is Admin-written and visible only to assigned opted-in teachers", async () => {
    await assertSucceeds(setDoc(consentRef, {
      registrationNumber: "AJ-100", className: "Class 1",
      guardianName: "Synthetic Guardian", relationship: "Parent",
      consentStatus: "CONSENTED", recordedAt: "2026-12-10 08:00:00",
      updatedBy: "biometric-admin", schemaVersion: 1
    }));
    await assertSucceeds(getDoc(doc(biometricTeacher, `schools/${SCHOOL}/faceConsents/consent-AJ-100`)));
    await assertFails(getDoc(doc(biometricTeacherOtherClass, `schools/${SCHOOL}/faceConsents/consent-AJ-100`)));
    await assertFails(setDoc(doc(biometricTeacher, `schools/${SCHOOL}/faceConsents/consent-AJ-101`), {
      registrationNumber: "AJ-101", className: "Class 1",
      guardianName: "Synthetic Guardian", relationship: "Parent",
      consentStatus: "CONSENTED", recordedAt: "2026-12-10 08:00:00",
      updatedBy: "biometric-teacher", schemaVersion: 1
    }));
  });

  const deviceId = "teacher-device-12345678";
  await check("Teacher may register only its own device public key and trusted class list", async () => {
    await assertSucceeds(setDoc(doc(biometricTeacher, `schools/${SCHOOL}/biometricDevices/biometric-teacher_${deviceId}`), {
      uid: "biometric-teacher", deviceId, publicKey: "K".repeat(512),
      classIds: ["Class 1"], updatedAt: serverTimestamp(),
      active: true, schemaVersion: 1
    }));
    await assertFails(setDoc(doc(biometricTeacherOtherClass, `schools/${SCHOOL}/biometricDevices/biometric-teacher_${deviceId}`), {
      uid: "biometric-teacher", deviceId, publicKey: "K".repeat(512),
      classIds: ["Class 1"], updatedAt: serverTimestamp(),
      active: true, schemaVersion: 1
    }));
    await assertSucceeds(getDoc(doc(biometricAdmin, `schools/${SCHOOL}/biometricDevices/biometric-teacher_${deviceId}`)));
  });

  const envelopeId = "envelope_" + "c".repeat(64);
  const envelope = {
    targetUid: "biometric-teacher", deviceId, registrationNumber: "AJ-100",
    className: "Class 1", policyAuthorizedAt: "2026-12-10 08:00:00",
    iv: "a".repeat(24), wrappedKey: "b".repeat(256),
    ciphertext: "c".repeat(512), targetKeyFingerprint: "d".repeat(64),
    templateVersion: "e".repeat(64), updatedBy: "biometric-admin",
    updatedAt: serverTimestamp(), schemaVersion: 1
  };
  await check("Encrypted face envelopes are Admin-published and teacher-readable only for own UID and class", async () => {
    await assertSucceeds(setDoc(doc(biometricAdmin, `schools/${SCHOOL}/faceTemplateEnvelopes/${envelopeId}`), envelope));
    await assertSucceeds(getDoc(doc(biometricTeacher, `schools/${SCHOOL}/faceTemplateEnvelopes/${envelopeId}`)));
    await assertFails(getDoc(doc(biometricTeacherOtherClass, `schools/${SCHOOL}/faceTemplateEnvelopes/${envelopeId}`)));
    await assertFails(getDoc(doc(teacherOne, `schools/${SCHOOL}/faceTemplateEnvelopes/${envelopeId}`)));
    await assertFails(setDoc(doc(biometricTeacher, `schools/${SCHOOL}/faceTemplateEnvelopes/forged`), envelope));
  });


  await check("Branch tenant keeps student, attendance, teacher profile and permission records isolated from Main Campus", async () => {
    await assertSucceeds(setDoc(doc(branchAdmin, `schools/${SCHOOL}-north/students/student-NORTH-001`), {
      localId: 101, registrationNumber: "NORTH-001", name: "North Synthetic Student",
      className: "Class 1", updatedBy: "branch-admin", schemaVersion: 1
    }));
    await assertSucceeds(getDoc(doc(branchTeacher, `schools/${SCHOOL}-north/students/student-NORTH-001`)));
    await assertFails(getDoc(doc(branchTeacher, `schools/${SCHOOL}/students/student-AJ-010`)));
    await assertFails(getDoc(doc(teacherOne, `schools/${SCHOOL}-north/students/student-NORTH-001`)));

    await assertSucceeds(setDoc(doc(branchAdmin, `schools/${SCHOOL}-north/attendance/NORTH-001_${DAY}`), {
      ...attendance("branch-admin"), registrationNumber: "NORTH-001",
      studentName: "North Synthetic Student", updatedBy: "branch-admin"
    }));
    await assertSucceeds(getDoc(doc(branchTeacher, `schools/${SCHOOL}-north/attendance/NORTH-001_${DAY}`)));
    await assertFails(getDoc(doc(teacherOne, `schools/${SCHOOL}-north/attendance/NORTH-001_${DAY}`)));

    await assertSucceeds(setDoc(doc(branchAdmin, `schools/${SCHOOL}-north/teacherProfiles/branch-teacher`), {
      teacherUid: "branch-teacher", name: "North Teacher", qualification: "B.Ed",
      className: "Class 1", updatedBy: "branch-admin",
      updatedAt: serverTimestamp(), schemaVersion: 1
    }));
    await assertSucceeds(getDoc(doc(branchTeacher, `schools/${SCHOOL}-north/teacherProfiles/branch-teacher`)));
    await assertFails(getDoc(doc(branchTeacher, `schools/${SCHOOL}/teacherProfiles/branch-teacher`)));

    await assertSucceeds(setDoc(doc(branchAdmin, `schools/${SCHOOL}-north/teacherPermissions/branch-teacher`), {
      teacherUid: "branch-teacher", attendance: true, students: true, reports: true,
      sms: false, teacherManage: false, updatedBy: "branch-admin",
      updatedAt: serverTimestamp(), schemaVersion: 1
    }));
    await assertSucceeds(getDoc(doc(branchTeacher, `schools/${SCHOOL}-north/teacherPermissions/branch-teacher`)));
    await assertFails(getDoc(doc(branchTeacher, `schools/${SCHOOL}/teacherPermissions/branch-teacher`)));
  });

  await check("Branch Admin and assigned teacher cannot cross-read or write another branch tenant", async () => {
    await assertFails(getDoc(doc(branchAdmin, `schools/${SCHOOL}-south/attendance/missing`)));
    await assertFails(setDoc(doc(branchAdmin, `schools/${SCHOOL}-south/attendance/SOUTH-001_${DAY}`), {
      ...attendance("branch-admin"), registrationNumber: "SOUTH-001", updatedBy: "branch-admin"
    }));
    await assertFails(getDoc(doc(branchTeacher, `schools/${SCHOOL}-south/teacherProfiles/branch-teacher`)));
    await assertFails(setDoc(doc(branchTeacher, `schools/${SCHOOL}-south/attendance/SOUTH-002_${DAY}`), {
      ...attendance("branch-teacher"), registrationNumber: "SOUTH-002", updatedBy: "branch-teacher"
    }));
  });

  console.log(`\nFirestore rules checks passed: ${checks.length}`);
} finally {
  await env.cleanup();
}
