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

import compukter.network.Network

internal fun ip(text: String): Int {
    val parts = text.split('.')
    require(parts.size == 4)
    var result = 0
    for (part in parts) {
        require(part.length in 1..3)
        for (c in part) require(c in '0'..'9')
        val octet = part.toInt()
        require(octet in 0..255)
        result = (result shl 8) or octet
    }
    return result
}

internal fun format(n: Int): String =
    (n ushr 24).toString() + "." + ((n ushr 16) and 255) + "." + ((n ushr 8) and 255) + "." + (n and 255)

internal fun interfaceNumber(name: String): Int {
    return Network.interfaceIndex("/dev/net/" + name)
}
