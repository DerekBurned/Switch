package com.example.messenger

import assertk.assertThat
import assertk.assertions.containsAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

private val DEVICE_ONLY = arrayOf("file" to "objectbox", "file" to "e2ee")

class BackupRulesTest {

    @ParameterizedTest
    @ValueSource(strings = ["cloud-backup", "device-transfer"])
    fun `data extraction leaves the message store and identity keys on the device`(section: String) {
        val rules = parse("data_extraction_rules.xml").getElementsByTagName(section).item(0) as Element

        assertThat(excludes(rules)).containsAll(*DEVICE_ONLY)
    }

    @Test
    fun `full backup leaves the message store and identity keys on the device`() {
        val rules = parse("backup_rules.xml").documentElement

        assertThat(excludes(rules)).containsAll(*DEVICE_ONLY)
    }

    private fun parse(name: String) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/$name"))

    private fun excludes(rules: Element): List<Pair<String, String>> {
        val nodes = rules.getElementsByTagName("exclude")
        return (0 until nodes.length)
            .map { nodes.item(it) as Element }
            .map { it.getAttribute("domain") to it.getAttribute("path") }
    }
}
