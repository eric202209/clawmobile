package com.user.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Checks the rule files; what Android does with them needs a device. */
class BackupRulesTest {
    private fun root(name: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/$name")).documentElement

    private fun excluded(parent: Element): Set<String> {
        val rules = parent.getElementsByTagName("exclude")
        return (0 until rules.length).map { rules.item(it) as Element }
            .map { it.getAttribute("domain") + ":" + it.getAttribute("path") }.toSet()
    }

    @Test
    fun everyBackupPathLeavesTheCredentialsOut() {
        val expected = setOf("sharedpref:credentials.xml", "sharedpref:ed25519_prefs.xml", "file:datastore/")
        assertEquals(expected, excluded(root("res/xml/backup_rules.xml")))
        val rules = root("res/xml/data_extraction_rules.xml")
        for (path in listOf("cloud-backup", "device-transfer")) {
            assertEquals(expected, excluded(rules.getElementsByTagName(path).item(0) as Element))
        }
    }

    @Test
    fun theManifestUsesBothRuleFiles() {
        val app = root("AndroidManifest.xml").getElementsByTagName("application").item(0) as Element
        assertEquals("@xml/backup_rules", app.getAttribute("android:fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", app.getAttribute("android:dataExtractionRules"))
        assertTrue(File("src/main/java/com/user/data/CredentialStore.kt").readText().contains("FILE = \"credentials\""))
    }
}
