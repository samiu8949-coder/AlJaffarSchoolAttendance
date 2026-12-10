import { readFile } from "node:fs/promises";
import {
  initializeTestEnvironment,
  assertSucceeds,
  assertFails
} from "@firebase/rules-unit-testing";
import { ref, uploadBytes, getBytes, deleteObject } from "firebase/storage";

const projectId = "demo-al-jaffar-attendance";
const rules = await readFile(new URL("../../storage.rules", import.meta.url), "utf8");
const env = await initializeTestEnvironment({
  projectId,
  storage: { rules }
});

const SCHOOL = "school-test";
const admin = env.authenticatedContext("admin-uid", {
  schoolId: SCHOOL, role: "admin", cloudSyncEnabled: true
}).storage();
const teacher = env.authenticatedContext("teacher-one", {
  schoolId: SCHOOL, role: "teacher", cloudSyncEnabled: true,
  classIds: ["Class 1"]
}).storage();
const otherSchoolAdmin = env.authenticatedContext("other-admin", {
  schoolId: "other-school", role: "admin", cloudSyncEnabled: true
}).storage();
const anonymous = env.unauthenticatedContext().storage();

const checks = [];
async function check(name, action) {
  await action();
  checks.push(name);
  console.log("PASS " + name);
}

const bytes = new Uint8Array([0xff, 0xd8, 0xff, 0xd9]);
const photoPath = `schools/${SCHOOL}/studentPhotos/student-1/photo.jpg`;

try {
  await check("School Admin can upload and read an allowed student photo", async () => {
    await assertSucceeds(uploadBytes(ref(admin, photoPath), bytes, { contentType: "image/jpeg" }));
    await assertSucceeds(getBytes(ref(admin, photoPath)));
  });

  await check("Teacher cannot read or upload Admin-only student photos", async () => {
    await assertFails(getBytes(ref(teacher, photoPath)));
    await assertFails(uploadBytes(ref(teacher, photoPath), bytes, { contentType: "image/jpeg" }));
  });

  await check("A different school's Admin cannot read this school's photos", async () => {
    await assertFails(getBytes(ref(otherSchoolAdmin, photoPath)));
  });

  await check("Unauthenticated users cannot upload or read student photos", async () => {
    await assertFails(getBytes(ref(anonymous, photoPath)));
    await assertFails(uploadBytes(ref(anonymous, photoPath), bytes, { contentType: "image/jpeg" }));
  });

  await check("School Admin can delete a previously uploaded student photo", async () => {
    const target = ref(admin, `schools/${SCHOOL}/studentPhotos/student-2/delete-me.jpg`);
    await assertSucceeds(uploadBytes(target, bytes, { contentType: "image/jpeg" }));
    await assertSucceeds(deleteObject(target));
  });

  await check("Teacher cannot delete an Admin-managed student photo", async () => {
    const target = ref(admin, `schools/${SCHOOL}/studentPhotos/student-3/protected.jpg`);
    await assertSucceeds(uploadBytes(target, bytes, { contentType: "image/jpeg" }));
    await assertFails(deleteObject(ref(teacher, target.fullPath)));
  });

  await check("Face-data storage is denied even to School Admin", async () => {
    await assertFails(uploadBytes(
      ref(admin, `schools/${SCHOOL}/faceData/template.bin`),
      bytes,
      { contentType: "application/octet-stream" }
    ));
  });

  await check("Non-image content types are rejected for photo paths", async () => {
    await assertFails(uploadBytes(
      ref(admin, `schools/${SCHOOL}/studentPhotos/student-1/payload.txt`),
      bytes,
      { contentType: "text/plain" }
    ));
  });

  await check("Photos at or above the 5 MB limit are rejected", async () => {
    const oversized = new Uint8Array(5 * 1024 * 1024);
    await assertFails(uploadBytes(
      ref(admin, `schools/${SCHOOL}/studentPhotos/student-1/oversized.jpg`),
      oversized,
      { contentType: "image/jpeg" }
    ));
  });

  console.log(`\nStorage rules checks passed: ${checks.length}`);
} finally {
  await env.cleanup();
}
