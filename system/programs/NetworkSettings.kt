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

internal class Settings(val address: Int, val prefix: Int, val gateway: Int, val dns: Int) {
    fun text(): String {
        if (address == 0) return "auto"
        if (address == -1) return "dhcp"
        return "static " + format(address) + "/" + prefix + " " + format(gateway) + " " + format(dns)
    }
}

internal fun parseSettings(text: String): Settings {
    if (text == "auto") return Settings(0, 0, 0, 0)
    if (text == "dhcp") return Settings(-1, 0, 0, 0)
    val words = text.split(' ')
    require(words.size in 2..4 && words[0] == "static")
    val parts = words[1].split('/')
    require(parts.size == 2)
    val address = ip(parts[0])
    val prefix = parts[1].toIntOrNull() ?: 0
    val gateway = if (words.size >= 3) ip(words[2]) else 0
    val dns = if (words.size == 4) ip(words[3]) else 0
    require(address != 0 && address != -1 && prefix in 1..32 && dns != -1)
    val mask = -1 shl (32 - prefix)
    require(gateway == 0 || (gateway != address && gateway != -1 && (gateway and mask) == (address and mask)))
    return Settings(address, prefix, gateway, dns)
}
