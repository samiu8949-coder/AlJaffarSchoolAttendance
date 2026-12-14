package com.aljaffar.attendance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SchoolBranchesTest {
    private val baseSchool = "aljaffar-school"

    @Test fun adminMainTenantRemainsTheLegacySchoolId() {
        val claims = mapOf<String, Any>(
            "schoolId" to baseSchool,
            "role" to "admin"
        )
        assertEquals(baseSchool, resolveCloudSchoolId(claims, "main"))
        assertNull(resolveCloudSchoolId(claims, "north"))
    }

    @Test fun adminCanResolveOnlyExplicitlyGrantedSecondaryBranches() {
        val claims = mapOf<String, Any>(
            "schoolId" to baseSchool,
            "schoolIds" to listOf("$baseSchool-north", "$baseSchool-south"),
            "role" to "admin"
        )
        assertEquals(baseSchool, resolveCloudSchoolId(claims, "main"))
        assertEquals("$baseSchool-north", resolveCloudSchoolId(claims, "north"))
        assertEquals("$baseSchool-south", resolveCloudSchoolId(claims, "south"))
        assertNull(resolveCloudSchoolId(claims, "west"))
    }

    @Test fun teacherWithBranchAllowListCannotFallBackToMainOrAnotherBranch() {
        val claims = mapOf<String, Any>(
            "schoolId" to baseSchool,
            "schoolIds" to listOf("$baseSchool-north"),
            "role" to "teacher"
        )
        assertNull(resolveCloudSchoolId(claims, "main"))
        assertEquals("$baseSchool-north", resolveCloudSchoolId(claims, "north"))
        assertNull(resolveCloudSchoolId(claims, "south"))
    }

    @Test fun teacherMayUseMainAndSecondaryOnlyWhenBothAreListed() {
        val claims = mapOf<String, Any>(
            "schoolId" to baseSchool,
            "schoolIds" to listOf(baseSchool, "$baseSchool-north"),
            "role" to "teacher"
        )
        assertEquals(baseSchool, resolveCloudSchoolId(claims, "main"))
        assertEquals("$baseSchool-north", resolveCloudSchoolId(claims, "north"))
    }

    @Test fun legacyTeacherWithoutSchoolIdsRetainsMainOnly() {
        val claims = mapOf<String, Any>(
            "schoolId" to baseSchool,
            "role" to "teacher"
        )
        assertEquals(baseSchool, resolveCloudSchoolId(claims, "main"))
        assertNull(resolveCloudSchoolId(claims, "north"))
    }

    @Test fun invalidBranchCodesAndTenantOverflowFailClosed() {
        val claims = mapOf<String, Any>(
            "schoolId" to "a".repeat(60),
            "schoolIds" to listOf("a".repeat(60) + "-north"),
            "role" to "admin"
        )
        assertNull(resolveCloudSchoolId(claims, "UPPER"))
        assertNull(resolveCloudSchoolId(claims, "x"))
        assertNull(resolveCloudSchoolId(claims, "north"))
        assertNull(resolveCloudSchoolId(mapOf("schoolId" to "bad id"), "main"))
    }
}
