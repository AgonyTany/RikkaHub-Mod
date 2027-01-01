package me.rerere.mod.runtime

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Capability declarations and ordinary synthetic metadata only.
 * No adapter, network, skill runner or actual user configuration is used. */
class NativeSkillMetadataClassificationTest {
    private fun metadata(server: String? = null): String = buildJsonObject {
        put("name", "use_skill")
        put("args", buildJsonObject {
            put("name", "ordinary-reference")
            if (server != null) put("server", server)
        })
    }.toString()

    @Test fun ordinaryLocalSkillRetainsItsExistingToolClassification() {
        assertEquals(setOf(Access.RUN,Access.TOOLS),requiredNativeAccess(Port.SKILL,metadata()))
    }

    @Test fun ordinaryConfiguredRemoteSkillCarriesTheExistingNetworkCategory() {
        assertEquals(setOf(Access.RUN,Access.TOOLS,Access.NETWORK),
            requiredNativeAccess(Port.SKILL,metadata("Configured notes service")))
    }

    @Test fun existingOrdinaryClassesStayConsistent() {
        assertEquals(setOf(Access.RUN,Access.TOOLS,Access.NETWORK),requiredNativeAccess(Port.MCP,"{}"))
        assertEquals(setOf(Access.RUN,Access.NETWORK,Access.TOOLS),requiredNativeAccess(Port.SEARCH,"{}"))
        assertEquals(setOf(Access.RUN,Access.HISTORY,Access.TOOLS),requiredNativeAccess(Port.HISTORY,"{}"))
    }

    @Test fun ordinaryOriginMetadataPreservesLocalAbsenceAndConfiguredServerLabel() {
        val local=buildJsonObject { put("name","ordinary-reference") }
        val serverBacked=buildJsonObject {
            put("name","ordinary-reference")
            put(NativeSkillMetadata.SERVER_ARGUMENT,"NotesService")
        }
        assertNull(NativeSkillMetadata.server(local))
        assertEquals("NotesService",NativeSkillMetadata.server(serverBacked))
        assertEquals(setOf(Access.RUN,Access.TOOLS),requiredNativeAccess(Port.SKILL,"{}"))
    }
}
