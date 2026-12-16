const { onSchedule } = require("firebase-functions/v2/scheduler");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore, Timestamp } = require("firebase-admin/firestore");
const { getStorage } = require("firebase-admin/storage");

initializeApp();

/**
 * Temporary unrecognized face crops expire after 24 hours.
 * This server-side cleanup removes both the image object and its Firestore
 * review record; it does not touch enrolled student photos or face templates.
 */
exports.deleteExpiredUnrecognizedFaceSnapshots = onSchedule(
  { schedule: "every 60 minutes", timeZone: "Asia/Karachi", region: "asia-south1", maxInstances: 1 },
  async () => {
    const db = getFirestore();
    const bucket = getStorage().bucket();
    const expired = await db.collectionGroup("unrecognizedFaceSnapshots")
      .where("expiresAt", "<=", Timestamp.now())
      .limit(250)
      .get();

    for (const doc of expired.docs) {
      const data = doc.data();
      const path = typeof data.storagePath === "string" ? data.storagePath : "";
      if (path.startsWith("schools/") && path.includes("/unrecognizedFaceSnapshots/")) {
        await bucket.file(path).delete({ ignoreNotFound: true }).catch((error) => {
          if (error.code !== 404) throw error;
        });
      }
      await doc.ref.delete();
    }
    return { deleted: expired.size };
  }
);
