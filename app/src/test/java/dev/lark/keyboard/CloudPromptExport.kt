package dev.lark.keyboard

import org.junit.Test
import java.io.File

/**
 * Writes the cleanup prompts to `app/build/cloud/prompts.json` for the LarkBoard Cloud gateway
 * (`server/`), so the server always uses exactly the app's prompts. `server/deploy.sh` runs this.
 */
class CloudPromptExport {
    @Test
    fun export() {
        // Portuguese ones beside the English, as "PT_BASIC": phones ask by name (CloudRefiner).
        Lang.portuguese = false
        val english = Style.entries.filter { !it.byRule }.map { it.name to CleanupPrompt.system(it) }
        Lang.portuguese = true
        val portuguese = Style.entries.mapNotNull { s -> PortuguesePrompts.system(s)?.let { "PT_${s.name}" to it } }
        val styles = (english + portuguese).joinToString(",\n") { (name, prompt) -> "  ${json(name)}: ${json(prompt)}" }
        val out = File("build/cloud/prompts.json")
        out.parentFile.mkdirs()
        out.writeText("{\n$styles\n}\n")
    }

    private fun json(s: String) = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}
