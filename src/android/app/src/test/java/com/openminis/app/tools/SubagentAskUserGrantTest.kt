package com.openminis.app.tools

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-subagent-ask-user] A sub-agent may ask the user a question instead of
 * guessing.
 *
 * Two separate gates have to agree, and this test pins both:
 *  - the capability catalog must NOT classify `ask_user` as hard-forbidden
 *    (that set is derived from FORBIDDEN_TOOLS), and it must sit in
 *    SUBAGENT_BASE, or the schema filter removes the tool entirely;
 *  - the built-in profiles express permissions as capability sets, so each
 *    one needs ASK_USER or its explicit allowlist drops the tool again.
 */
class SubagentAskUserGrantTest {

    @Test
    fun askUserIsGrantableToASubAgent() {
        assertTrue(AgentCapabilities.isToolGrantableToSubagent("ask_user"))
    }

    @Test
    fun everyBuiltInProfileCanAskTheUser() {
        for (profile in AgentProfiles.ALL) {
            assertTrue(
                "profile ${profile.id} cannot ask the user",
                "ask_user" in AgentCapabilities.toolsFor(profile.capabilities),
            )
        }
    }
}