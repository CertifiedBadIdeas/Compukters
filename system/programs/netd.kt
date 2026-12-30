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

import compukter.filesystem.FileSystem
import compukter.filesystem.Path
import compukter.network.Network
import compukter.network.NetworkDaemon
import compukter.process.Process

fun main(args: Array<String>) {
    if (args.size != 1 || args[0] != "serve" || Process.parentPid != 1) {
        println("Use net for settings or service start netd")
        Process.exit(1)
        return
    }
    try {
        val daemon = NetworkDaemon()
        val mask = Network.installedMask
        for (index in 0..8) {
            if (mask and (1 shl index) == 0) continue
            val file = Path("/etc/netd" + index + ".conf")
            try {
                val text = if (FileSystem.statOrNull(file) == null) "auto" else FileSystem.readText(file, 256).trim()
                if (text != "off") {
                    val cfg = parseSettings(text)
                    daemon.manage(index, cfg.address, cfg.prefix, cfg.gateway, cfg.dns)
                }
            } catch (failure: Exception) {
                println(Network.interfaceName(index) + " invalid settings")
            }
        }
        daemon.run()
    } catch (failure: Exception) {
        println(failure.message ?: "Network unavailable")
        Process.exit(1)
    }
}
