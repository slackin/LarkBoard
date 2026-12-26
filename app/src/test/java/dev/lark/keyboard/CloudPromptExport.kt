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
        val pack = Lang.pack
        Lang.pack = null
        write("build/cloud/prompts.json", Style.entries.filter { !it.byRule }.map { it.name to CleanupPrompt.system(it) })
        Lang.pack = pack
        // Other languages' are "PT_BASIC" and so on: phones ask by name (CloudRefiner). In git, so main can deploy them too.
        for (p in listOf(Portuguese, Spanish))
            write("../server/prompts-${p.code}.json", Style.entries.mapNotNull { s -> p.system(s)?.let { p.cloudName(s) to it } })
    }

    private fun write(path: String, prompts: List<Pair<String, String>>) {
        val out = File(path)
        out.parentFile.mkdirs()
        out.writeText(prompts.joinToString(",\n", "{\n", "\n}\n") { (name, prompt) -> "  ${json(name)}: ${json(prompt)}" })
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
