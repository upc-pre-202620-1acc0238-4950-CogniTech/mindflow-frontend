package com.cognitech.mindflow

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Evita que una pantalla muestre texto en un idioma distinto al elegido: toda cadena debe existir en
 * español (`values`) y en inglés (`values-en`), y ningún texto en español debe quedar sin traducir.
 */
class ResourcesParityTest {

    private fun load(folder: String): Map<String, String> {
        val file = File("src/main/res/$folder/strings.xml")
        assertTrue("No se encontró ${file.path}", file.exists())
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { i ->
            val node = nodes.item(i)
            node.attributes.getNamedItem("name").nodeValue to node.textContent.trim().trim('"')
        }
    }

    @Test
    fun `español e inglés tienen exactamente las mismas claves`() {
        val es = load("values")
        val en = load("values-en")

        assertEquals("Faltan en inglés", emptySet<String>(), es.keys - en.keys)
        assertEquals("Faltan en español", emptySet<String>(), en.keys - es.keys)
    }

    @Test
    fun `las cadenas iguales en ambos idiomas son solo marcas o símbolos`() {
        val es = load("values")
        val en = load("values-en")
        val allowedSame = setOf("app_name", "home_ai_card_label", "journal_legend_neutral")

        val untranslated = es.filter { (key, text) -> text == en[key] && text.length > 3 && key !in allowedSame }.keys

        assertEquals("Cadenas que parecen sin traducir", emptySet<String>(), untranslated)
    }

    @Test
    fun `el menú inferior y los planes no usan textos en inglés dentro del español`() {
        val es = load("values")

        assertEquals("Inicio", es["nav_home"])
        listOf("plans_feature_mood_journal_bold", "plans_feature_habit_tracker_bold", "plans_feature_interventions_bold")
            .forEach { key ->
                val text = es.getValue(key)
                assertTrue("$key sigue en inglés: $text", listOf("Mood", "Tracker", "Smart", "Dynamic").none { it in text })
            }
    }
}
