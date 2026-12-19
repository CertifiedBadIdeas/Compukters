/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import compukter.concurrent.Tasks
import compukter.filesystem.FileSystem
import compukter.filesystem.Path
import compukter.process.Ipc
import compukter.process.Process

private class Service(val name: String) {
    var pid = 0
    var state = "stopped"
    var policy = "never"
    var delay = 100
    var remaining = 0
    var retries = 0
    var error = ""
    var resolving = false
}

private fun validName(name: String): Boolean {
    if (name.length == 0 || name.length > 32) return false
    for (c in name) {
        if (c !in 'a'..'z' && c !in 'A'..'Z' && c !in '0'..'9' && c != '-' && c != '_') return false
    }
    return true
}

private fun value(text: String): String {
    val s = text.trim()
    return if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) s.substring(1, s.length - 1) else s
}

private fun strings(text: String): Array<String> {
    require(text.startsWith("[") && text.endsWith("]"))
    val body = text.substring(1, text.length - 1).trim()
    if (body.isEmpty()) return arrayOf<String>()
    val items = body.split(',')
    return Array(items.size) { i -> value(items[i]) }
}

private fun definition(name: String): Path = Path("/etc/services/$name.toml")
private fun marker(name: String): Path = Path("/etc/autostart/$name")
private fun enabled(name: String): Boolean = FileSystem.statOrNull(marker(name)) != null

private class Supervisor {
    private val services = ArrayList<Service>()

    private fun find(name: String): Service {
        require(validName(name))
        for (i in 0 until services.size) {
            if (services[i].name == name) return services[i]
        }
        require(services.size < 32)
        val service = Service(name)
        services.add(service)
        return service
    }

    private fun discover() {
        for (path in FileSystem.list(Path("/etc/services"), 64)) {
            val file = path.name ?: ""
            val name = file.removeSuffix(".toml")
            if (file.endsWith(".toml") && validName(name) && services.size < 32) find(name)
        }
    }

    private fun start(s: Service): Boolean {
        if (s.state == "running") return true
        if (s.resolving || s.state == "stopping") return false
        s.resolving = true
        s.state = "failed"
        s.remaining = 0
        s.error = "invalid service definition"
        try {
            var executable = ""
            var args = arrayOf<String>()
            var needs = arrayOf<String>()
            var after = arrayOf<String>()
            s.policy = "never"
            s.delay = 100
            for (raw in FileSystem.readLines(definition(s.name), 2048)) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val field = line.substringBefore('=').trim()
                val part = line.substringAfter('=').trim()
                when (field) {
                    "exec" -> executable = value(part)
                    "args" -> args = strings(part)
                    "restart" -> s.policy = value(part)
                    "restart_delay" -> s.delay = part.toInt()
                    "requires" -> needs = strings(part)
                    "after" -> after = strings(part)
                    "description" -> Unit
                    else -> return false
                }
            }
            if (!executable.startsWith("/") || s.delay !in 1..12000) return false
            if (s.policy != "always" && s.policy != "never" && s.policy != "on-failure") return false
            for (name in after) {
                if (validName(name) && enabled(name)) {
                    val dep = find(name)
                    if (dep.resolving) return false
                    if (dep.state == "stopped") start(dep)
                }
            }
            for (name in needs) {
                if (!start(find(name))) {
                    s.error = "dependency failed: $name"
                    return false
                }
            }
            s.pid = Process.spawn(Path(executable), args)
            if (s.pid <= 0) {
                s.error = "launch error " + s.pid
                return false
            }
            s.state = "running"
            s.error = ""
            return true
        } catch (failure: Exception) {
            s.error = failure.message ?: "bad configuration"
            return false
        } finally {
            s.resolving = false
        }
    }

    private fun stop(s: Service) {
        s.remaining = 0
        s.error = ""
        if (s.pid > 0 && Process.status(s.pid) == -1) {
            s.state = "stopping"
            Process.terminate(s.pid)
            var grace = 3
            while (grace > 0 && Process.status(s.pid) == -1) {
                Tasks.sleepTicks(1)
                grace--
            }
            if (Process.status(s.pid) == -1) Process.kill(s.pid)
            while (Process.status(s.pid) == -1) Tasks.sleepTicks(1)
        }
        s.state = "stopped"
    }

    private fun summary(s: Service): String {
        val auto = if (enabled(s.name)) "yes" else "no"
        val pid = if (s.state == "running") s.pid.toString() else "-"
        return s.name + " " + s.state + " " + auto + " " + pid
    }

    private fun command(request: String): String {
        val fields = request.split('\n')
        val action = fields[0]
        if (action == "list") {
            discover()
            var result = "NAME STATE AUTO PID"
            for (i in 0 until services.size) result += "\n" + summary(services[i])
            return result
        }
        if (fields.size < 2 || !validName(fields[1])) return "invalid service name"
        val name = fields[1]
        if (action == "add") {
            if (fields.size != 3 || !fields[2].startsWith("/") || fields[2].indexOf('"') >= 0) return "use service add NAME /path"
            if (FileSystem.statOrNull(definition(name)) != null) return "already installed"
            FileSystem.writeText(definition(name), "exec = \"" + fields[2] + "\"\n")
        }
        if (FileSystem.statOrNull(definition(name)) == null && action != "stop" && action != "disable") return "unknown service"
        val s = find(name)
        val now = fields.size == 3 && fields[2] == "--now"
        if (action == "enable") FileSystem.writeText(marker(name), "")
        if (action == "disable") FileSystem.deleteIfExists(marker(name))
        if (action == "stop" || action == "restart" || (action == "disable" && now)) stop(s)
        if (action == "start" || action == "restart" || (action == "enable" && now)) {
            s.retries = 0
            start(s)
        }
        if (action == "logs") {
            val log = Process.log(s.pid)
            return if (log.isEmpty()) "(empty)" else log
        }
        var result = summary(s)
        if (action == "status") result += "\nrestarts " + s.retries
        if (s.error.isNotEmpty()) result += "\n" + s.error
        return result
    }

    private fun supervise(): Boolean {
        var waiting = false
        for (i in 0 until services.size) {
            val s = services[i]
            if (s.state == "running") {
                val code = Process.status(s.pid)
                if (code != -1) {
                    s.state = if (code == 0) "stopped" else "failed"
                    s.error = "exit " + code
                    if (s.policy == "always" || (code != 0 && s.policy == "on-failure")) {
                        if (s.retries < 3) {
                            s.remaining = s.delay
                            s.state = "restarting"
                        } else {
                            s.state = "failed"
                            s.error += " (restart limit)"
                        }
                    }
                }
            }
            if (s.remaining > 0) waiting = true
        }
        return waiting
    }

    fun run() {
        check(Ipc.bind("system.init"))
        try {
            // Older installations can have Guest programs but no service directory yet.
            var fresh = false
            if (FileSystem.statOrNull(Path("/etc")) == null) {
                val home = FileSystem.openDirectory(Path("/home"))
                try {
                    fresh = home.read() == null
                } finally {
                    home.close()
                }
            }
            FileSystem.createDirectories(Path("/etc/services"))
            FileSystem.createDirectories(Path("/etc/autostart"))
            if (FileSystem.statOrNull(Path("/bin/netd")) != null) {
                for (nic in 0..2) {
                    val device = if (nic == 2) "wlan0" else "eth" + nic
                    val file = definition("netd" + nic)
                    if (FileSystem.statOrNull(file) == null) {
                        FileSystem.writeText(file, "exec = \"/bin/netd\"\nargs = [\"serve\", \"" + device + "\"]\n")
                    }
                }
                if (fresh) FileSystem.writeText(marker("netd0"), "")
            }
            discover()
            for (i in 0 until services.size) {
                val s = services[i]
                if (enabled(s.name) && s.state == "stopped") start(s)
            }
        } catch (failure: Exception) {
            println("init: " + failure.message)
        }
        var shell = Process.foreground(Path("/bin/shell"))
        while (true) {
            if (shell <= 0) {
                println("shell launch failed " + shell)
                return
            }
            if (Process.status(shell) != -1) shell = Process.foreground(Path("/bin/shell"))
            val waiting = supervise()
            val message = Ipc.receive(!waiting)
            if (message != null) {
                try {
                    val reply = command(message.text())
                    if (!Ipc.sendText(message.sender, reply)) Ipc.sendText(message.sender, "response too long")
                } catch (failure: Exception) {
                    Ipc.sendText(message.sender, failure.message ?: "invalid request")
                }
            }
            if (waiting) {
                Tasks.sleepTicks(1)
                for (i in 0 until services.size) {
                    val s = services[i]
                    if (s.remaining > 0) {
                        s.remaining--
                        if (s.remaining == 0) {
                            s.retries++
                            start(s)
                        }
                    }
                }
            }
        }
    }
}

fun main() {
    Supervisor().run()
}
