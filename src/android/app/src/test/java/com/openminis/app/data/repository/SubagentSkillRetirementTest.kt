package com.openminis.app.data.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two retired bundled sub-agent skills must only be removed when the
 * installed copy is still exactly a released bundle. User edits survive.
 */
class SubagentSkillRetirementTest {

    @Test
    fun `an edited retired skill is not treated as a pristine bundle copy`() {
        assertFalse(
            SkillRetirement.isRetiredBundledSkillCopy(
                "general-agent",
                "---\nname: general-agent\nversion: 1.6.0\n---\n\nmy own prompt",
            ),
        )
        assertFalse(
            SkillRetirement.isRetiredBundledSkillCopy(
                "read-only-researcher",
                "---\nname: read-only-researcher\nversion: 1.3.0\n---\n\nmy own prompt",
            ),
        )
    }

    @Test
    fun `unknown or ordinary skills are never retired`() {
        assertFalse(SkillRetirement.isRetiredBundledSkillCopy("github-ops", "---\nname: github-ops\n---\n"))
        assertFalse(SkillRetirement.isRetiredBundledSkillCopy("my-custom-agent", "---\nname: my-custom-agent\n---\n"))
    }

    @Test
    fun `the retirement table covers exactly the two removed assets`() {
        assertTrue(SkillRetirement.RETIRED_BUNDLED_SKILL_FINGERPRINTS.containsKey("general-agent"))
        assertTrue(SkillRetirement.RETIRED_BUNDLED_SKILL_FINGERPRINTS.containsKey("read-only-researcher"))
        assertTrue(SkillRetirement.RETIRED_BUNDLED_SKILL_FINGERPRINTS.size == 2)
    }
}
