package me.rerere.mod.runtime

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import me.rerere.mod.plugins.PluginManifest
import org.junit.Assert.*
import org.junit.Test

class PolicyRecoveryTest {
    @Test fun lostPreviouslySavedPolicyDoesNotAllowExecution() {
        val dir=Files.createTempDirectory(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath(),"policy-fixture").toFile()
        try {
            val spec=PluginManifest.parse("""{"id":"fixture","name":"Fixture","api":1,"version":"1.0.0","category":"TOOL","permissions":["script.run"],"contributions":[{"key":"main","kind":"CHAT_TOOL","invocation":"LOAD"}]}""")
            val who=Identity(spec.id,"a".repeat(64))
            val original=PermissionEngine(LocalPolicyStore(dir))
            assertEquals(Choice.ALLOW,original.decide(who,spec,Access.RUN.key))
            original.replace(Policy(plugins=mapOf(who.key to Rule(choices=mapOf(Access.RUN.key to Choice.DENY)))))
            assertTrue(File(dir,"plugin-permissions-v1.json").delete())
            val unavailable=PermissionEngine(LocalPolicyStore(dir))
            assertFalse(unavailable.isHealthy())
            assertEquals(Choice.DENY,unavailable.decide(who,spec,Access.RUN.key))
            assertTrue(runCatching { unavailable.replace(Policy()) }.isFailure)
            unavailable.recover()
            assertTrue(unavailable.isHealthy())
            assertEquals(Choice.ASK,unavailable.decide(who,spec,Access.RUN.key))
            assertEquals(Choice.ASK,PermissionEngine(LocalPolicyStore(dir)).decide(who,spec,Access.RUN.key))
        } finally {dir.deleteRecursively()}
    }

    @Test fun legacyPolicyMigratesWithoutChangingDecisionsAndLaterIncompleteFileIsClosed() {
        val dir=Files.createTempDirectory(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath(),"legacy-policy-fixture").toFile()
        try {
            val spec=PluginManifest.parse("""{"id":"fixture","name":"Fixture","api":1,"version":"1.0.0","category":"TOOL","permissions":["script.run"],"contributions":[{"key":"main","kind":"CHAT_TOOL","invocation":"LOAD"}]}""")
            val who=Identity(spec.id,"a".repeat(64))
            val legacy=Policy(defaults=mapOf(Access.RUN.key to Choice.DENY))
            val file=File(dir,"plugin-permissions-v1.json")
            file.writeText(Json.encodeToString(Policy.serializer(),legacy))
            val migrated=PermissionEngine(LocalPolicyStore(dir))
            assertTrue(migrated.isHealthy())
            assertEquals(legacy,migrated.snapshot())
            assertEquals(Choice.DENY,migrated.decide(who,spec,Access.RUN.key))
            assertEquals(setOf("schema","mode","defaults","plugins"),Json.parseToJsonElement(file.readText()).jsonObject.keys)
            // This sparse mode selection could have been a valid old file, but once
            // the local store records a complete-format migration it is incomplete.
            file.writeText("""{"mode":"DEVELOPER"}""")
            val reopened=PermissionEngine(LocalPolicyStore(dir))
            assertFalse(reopened.isHealthy())
            assertEquals(Choice.DENY,reopened.decide(who,spec,Access.RUN.key))
            reopened.recover()
            assertTrue(PermissionEngine(LocalPolicyStore(dir)).isHealthy())
            assertEquals(Choice.ASK,PermissionEngine(LocalPolicyStore(dir)).decide(who,spec,Access.RUN.key))
        } finally {dir.deleteRecursively()}
    }
}
