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
        val styles = Style.entries.filter { !it.byRule }.joinToString(",\n") { "  ${json(it.name)}: ${json(CleanupPrompt.system(it))}" }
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
