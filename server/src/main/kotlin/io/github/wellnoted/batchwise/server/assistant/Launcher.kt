package io.github.wellnoted.batchwise.server.assistant

import java.io.File

/**
 * Turns a configured CLI path into a command Java can start.
 *
 * On Windows, npm installs a CLI as wrapper scripts (`claude.ps1`,
 * `claude.cmd` and an extensionless shell script) that Java can't run, or
 * can't pass arguments through safely. Those are read to find the real
 * program: a `.exe`, or a `.js` file to run with node. A bare name such as
 * `claude` is looked up on PATH the same way.
 */
object Launcher {
    private val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
    private val SHIM_EXTENSIONS = setOf("ps1", "cmd", "bat")
    private val SCRIPT_EXTENSIONS = setOf("js", "cjs", "mjs")

    /** The npm shim formats name their target relative to the shim's folder as `%dp0%\…` or `$basedir/…`. */
    private val SHIM_TARGET = Regex("""(?:%dp0%|\${'$'}basedir)[\\/]([^"'\s]+?\.(?:exe|js|cjs|mjs))""", RegexOption.IGNORE_CASE)

    fun resolve(executable: String, windows: Boolean = isWindows, path: String? = System.getenv("PATH")): List<String> {
        if (!windows) return listOf(executable)
        val file = locate(executable, path) ?: return listOf(executable)
        val ext = file.extension.lowercase()
        if (ext == "exe" || ext == "com") return listOf(file.path)
        if (ext !in SHIM_EXTENSIONS && ext.isNotEmpty()) return listOf(file.path)

        val target = runCatching { file.readText() }.getOrNull()
            ?.let { text -> SHIM_TARGET.findAll(text).map { it.groupValues[1] }.firstOrNull { !it.endsWith("node.exe", ignoreCase = true) } }
            ?.let { File(file.parentFile, it.replace('/', File.separatorChar).replace('\\', File.separatorChar)) }
            ?: throw IllegalArgumentException(
                "$executable is a script Java can't run. Point it at the program itself, e.g. claude.exe " +
                    "(run `where.exe claude` in cmd to find it).",
            )
        return if (target.extension.lowercase() in SCRIPT_EXTENSIONS) {
            val node = File(file.parentFile, "node.exe").takeIf { it.isFile }?.path ?: "node"
            listOf(node, target.path)
        } else {
            listOf(target.path)
        }
    }

    /** The file [executable] names: as given, or found on PATH like Windows does, preferring a real .exe over npm's scripts. */
    private fun locate(executable: String, path: String?): File? {
        val given = File(executable)
        val hasDir = executable.contains('\\') || executable.contains('/')
        val dirs = if (hasDir) listOf(given.absoluteFile.parentFile) else path.orEmpty().split(File.pathSeparatorChar).filter { it.isNotBlank() }.map(::File)
        val name = given.name
        val candidates = if (given.extension.isNotEmpty()) listOf(name) else listOf("$name.exe", "$name.cmd", "$name.ps1", name)
        for (dir in dirs) for (c in candidates) File(dir, c).takeIf { it.isFile }?.let { return it }
        return null
    }
}
