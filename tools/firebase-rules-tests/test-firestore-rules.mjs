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
  schoolId: SCHOOL, role: "admin", cloudSyncEnabled: true
}).firestore();
const adminStudentSync = env.authenticatedContext("admin-student-sync", {
  schoolId: SCHOOL, role: "admin", cloudSyncEnabled: true,
  studentCloudSyncEnabled: true
}).firestore();
const teacherOne = env.authenticatedContext("teacher-one", {
  schoolId: SCHOOL, role: "teacher", cloudSyncEnabled: true,
  classIds: ["Class 1"]
}).firestore();
const teacherTwo = env.authenticatedContext("teacher-two", {
  schoolId: SCHOOL, role: "teacher", cloudSyncEnabled: true,
  classIds: ["Class 2"]
}).firestore();
const otherSchoolAdmin = env.authenticatedContext("other-admin", {
  schoolId: "other-school", role: "admin", cloudSyncEnabled: true
}).firestore();
const anonymous = env.unauthenticatedContext().firestore();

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

  console.log(`\nFirestore rules checks passed: ${checks.length}`);
} finally {
  await env.cleanup();
}
