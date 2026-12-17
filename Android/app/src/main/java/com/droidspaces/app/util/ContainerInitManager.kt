package com.droidspaces.app.util

import android.content.Context
import android.util.Log

/** How a service stands, the union over the four init systems. */
enum class ServiceStatus { ENABLED_RUNNING, ENABLED_STOPPED, DISABLED_STOPPED, ABNORMAL, STATIC, MASKED, UNKNOWN }

data class ServiceInfo(
    val name: String,
    val description: String,
    val status: ServiceStatus,
    val isEnabled: Boolean,
    val isRunning: Boolean,
    val isMasked: Boolean = false,
    val isStatic: Boolean = false,
)

// What timeout(1) exits with; a command the deadline ended reports it too
private const val EXIT_TIMED_OUT = 124

// A service action is killed at this deadline, so it must outlast a slow honest one: systemd
// gives a unit 90 s to stop before it kills it itself. Past two minutes the tool is stuck
private const val ACTION_TIMEOUT_MS = 2 * 60_000L

data class CommandResult(val exitCode: Int, val output: List<String>, val error: List<String>) {
    val isSuccess: Boolean get() = exitCode == 0
    val timedOut: Boolean get() = exitCode == EXIT_TIMED_OUT
}

/**
 * What the four init-system managers share: a query script shipped as an asset
 * and handed to a shell inside the container, a bounded runner for the
 * management commands, the availability probe, and the list build from the
 * NAME|DESCRIPTION lines the scripts print. Every service name that reaches a
 * command passes [isSafeServiceName] first: it was discovered inside a rootfs
 * that may be hostile, and this class builds commands for a host-root shell.
 */
abstract class ContainerInitManager(
    private val scriptAsset: String,
    private val probeCommand: String,
) {
    private val tag = javaClass.simpleName
    private var script: String? = null

    companion object {
        // Letters, digits and the punctuation real unit names use (systemd templates
        // carry '@', some units ':'). No quotes, '$', ';', '|', '&', backticks or
        // whitespace, so a name that passes can be embedded literally.
        private val SAFE_SERVICE_NAME = Regex("^[A-Za-z0-9_.@:+-]+$")

        fun isSafeServiceName(name: String): Boolean = SAFE_SERVICE_NAME.matches(name)
    }

    fun initialize(context: Context) {
        if (script == null) {
            script = try {
                context.assets.open(scriptAsset).bufferedReader().use { it.readText() }
            } catch (e: Exception) {
                Log.e(tag, "Failed to load $scriptAsset from assets", e)
                null
            }
        }
    }

    private fun inContainer(containerName: String, command: String) =
        "${Constants.DROIDSPACES_BINARY_PATH} --name=${ContainerCommandBuilder.quote(containerName)} run ${ContainerCommandBuilder.quote(command)}"

    /**
     * The query script as the argument of a shell in the container, with [flag]
     * (and a service name) as its positional arguments. `run` hands an argument
     * that contains a space to /bin/sh -c, so the script arrives verbatim and
     * needs no tool from the container to be unpacked.
     *
     * It used to be base64-encoded and decoded with `base64 -d` inside the
     * container. On an image without that command - OpenWrt 25.x no longer ships
     * coreutils-base64 - the decoder failed mid-pipeline, sh got empty input and
     * exited 0, and every service list silently came back empty instead of
     * reporting an error. sh and its builtins are all this needs now.
     */
    private fun scriptCommand(flag: String, name: String? = null): String? {
        val text = script ?: return null
        val args = if (name == null) flag else "$flag ${ContainerCommandBuilder.quote(name)}"
        return "sh -c ${ContainerCommandBuilder.quote(text)} sh $args"
    }

    /** A deadline that passed becomes exit code 124 and one line saying so, which every screen can show. */
    private fun RootResult.bounded(command: String, timeoutMs: Long): CommandResult {
        if (!timedOut) return CommandResult(code, out, err)
        // The first token names the tool; the rest may be a base64 blob logcat would truncate.
        Log.e(tag, "Command timed out: ${command.take(120)}")
        return CommandResult(EXIT_TIMED_OUT, listOf("Command timed out after ${timeoutMs / 1000} seconds"), emptyList())
    }

    /**
     * [command] inside the container, as a read: it never waits behind a change. A
     * container that does not answer (a frozen cgroup stops whatever enters it) costs
     * [READ_TIMEOUT_MS], then the command is killed.
     */
    protected suspend fun exec(containerName: String, command: String): CommandResult =
        Root.read(inContainer(containerName, command)).bounded(command, READ_TIMEOUT_MS)

    /**
     * [command] inside the container, one at a time with every other change. A hung
     * init tool is killed at [ACTION_TIMEOUT_MS], and so is a stop or a restart it was
     * in the middle of, which is why the deadline is that long.
     */
    protected suspend fun change(containerName: String, command: String): CommandResult =
        Root.change(inContainer(containerName, command), ACTION_TIMEOUT_MS).bounded(command, ACTION_TIMEOUT_MS)

    /** The query script's output for one flag; false when the script is missing or failed. */
    protected suspend fun runScript(containerName: String, flag: String): Pair<Boolean, List<String>> {
        val command = scriptCommand(flag) ?: return Pair(false, emptyList())
        val result = exec(containerName, command)
        // An empty list would read as "no services", so the screen gets its unavailable state
        check(!result.timedOut) { "$scriptAsset $flag: no answer from $containerName" }
        return Pair(result.isSuccess, result.output)
    }

    /** The script's own action on a service, for an init whose script owns the tool paths. */
    protected fun scriptAction(flag: String, name: String): String? = scriptCommand(flag, name)

    /** A management command, bounded by [ACTION_TIMEOUT_MS] so a hung init tool cannot hang the screen. */
    suspend fun run(containerName: String, command: String): CommandResult = change(containerName, "$command 2>&1")

    /** Every action's gate: a name the allow-list rejects never reaches a command. */
    protected suspend fun action(containerName: String, serviceName: String, command: (String) -> String?): CommandResult {
        if (!isSafeServiceName(serviceName))
            return CommandResult(2, emptyList(), listOf("Invalid service name: $serviceName"))
        val cmd = command(serviceName) ?: return CommandResult(1, emptyList(), listOf("$scriptAsset not loaded"))
        return run(containerName, cmd)
    }

    suspend fun isAvailable(containerName: String): Boolean = exec(containerName, probeCommand).isSuccess

    /** NAME|DESCRIPTION lines, or bare names, as a name-to-description map. */
    protected fun pairs(lines: List<String>): Map<String, String> = lines.mapNotNull { line ->
        val parts = line.split("|", limit = 2)
        val name = parts[0].trim()
        if (name.isBlank()) null else name to parts.getOrElse(1) { "" }.trim()
    }.toMap()

    /** One service with the status its flags imply, as every list build decided it. */
    protected fun service(
        name: String, description: String, enabled: Boolean, running: Boolean,
        masked: Boolean = false, static: Boolean = false,
    ) = ServiceInfo(
        name, description,
        when {
            masked -> ServiceStatus.MASKED
            static -> ServiceStatus.STATIC
            enabled -> if (running) ServiceStatus.ENABLED_RUNNING else ServiceStatus.ENABLED_STOPPED
            running -> ServiceStatus.ABNORMAL
            else -> ServiceStatus.DISABLED_STOPPED
        },
        enabled, running, masked, static,
    )
}
