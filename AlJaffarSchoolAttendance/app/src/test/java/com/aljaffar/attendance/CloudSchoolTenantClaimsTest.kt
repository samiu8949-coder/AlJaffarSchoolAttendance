package com.aljaffar.attendance

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSchoolTenantClaimsTest {
    private val base = "aljaffar-main"

    @Test fun adminCanUseBaseTenantAndExplicitBranches() {
        val claims = mapOf<String, Any>(
            "schoolId" to base,
            "schoolIds" to listOf("$base-north"),
            "role" to "admin"
        )
        assertTrue(hasTrustedSchoolTenant(claims, base))
        assertTrue(hasTrustedSchoolTenant(claims, "$base-north"))
        assertFalse(hasTrustedSchoolTenant(claims, "$base-south"))
    }

    @Test fun teacherWithBranchAllowListCannotFallBackToBaseTenant() {
        val claims = mapOf<String, Any>(
            "schoolId" to base,
            "schoolIds" to listOf("$base-north"),
            "role" to "teacher"
        )
        assertFalse(hasTrustedSchoolTenant(claims, base))
        assertTrue(hasTrustedSchoolTenant(claims, "$base-north"))
        assertFalse(hasTrustedSchoolTenant(claims, "$base-south"))
    }

    @Test fun teacherCanUseMainOnlyWhenMainIsExplicitlyListed() {
        val claims = mapOf<String, Any>(
            "schoolId" to base,
            "schoolIds" to listOf(base, "$base-north"),
            "role" to "teacher"
        )
        assertTrue(hasTrustedSchoolTenant(claims, base))
        assertTrue(hasTrustedSchoolTenant(claims, "$base-north"))
    }

    @Test fun legacyTeacherWithoutBranchListRetainsBaseTenantOnly() {
        val claims = mapOf<String, Any>("schoolId" to base, "role" to "teacher")
        assertTrue(hasTrustedSchoolTenant(claims, base))
        assertFalse(hasTrustedSchoolTenant(claims, "$base-north"))
    }

    @Test fun unknownRolesCannotResolveSchoolTenant() {
        val claims = mapOf<String, Any>("schoolId" to base, "role" to "student")
        assertFalse(hasTrustedSchoolTenant(claims, base))
    }
}
