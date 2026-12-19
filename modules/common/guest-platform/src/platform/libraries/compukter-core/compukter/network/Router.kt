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

package compukter.network

import compukter.io.IOException

/** Static routes through either of two physical interfaces. */
public class Router(private val first: IpStack, private val second: IpStack) {
    private val routes = ArrayList<Route>()

    public fun route(network: Int, prefix: Int, nic: Int, gateway: Int) {
        require(routes.size < 32 && (nic == first.nic || nic == second.nic))
        val mask = Wire.mask(prefix)
        require((network and mask) == network)
        val port = if (nic == first.nic) first else second
        require(port.onLink(gateway) && gateway != 0 && gateway != -1 && gateway != port.address)
        routes.add(Route(network, prefix, nic, gateway))
    }

    /** At most one packet per direction. The caller owns scheduling and shutdown. */
    public fun step(): Int {
        require(first.nic != second.nic)
        first.forwarding = true
        second.forwarding = true
        var sent = 0
        if (forward(first)) sent++
        if (forward(second)) sent++
        return sent
    }

    private fun forward(input: IpStack): Boolean {
        val p = input.poll() ?: return false
        if (p.destination == -1 || p.destination == 0 || p.source == 0 || p.source == -1) return false
        if (Wire.linkLocal(p.destination) || Wire.linkLocal(p.source)) return false
        if (p.destination == first.address || p.destination == second.address) return false
        if (p.ttl <= 1) {
            Icmp.error(input, p, 11, 0)
            return false
        }
        var best = -1
        var target = p.destination
        var nic = -1
        if (first.onLink(target)) {
            best = first.prefixLength
            nic = first.nic
        }
        if (second.onLink(target) && second.prefixLength > best) {
            best = second.prefixLength
            nic = second.nic
        }
        for (r in routes) {
            if (r.prefix > best && (p.destination and Wire.mask(r.prefix)) == r.network) {
                best = r.prefix
                nic = r.nic
                target = r.gateway
            }
        }
        if (nic == -1 || nic == input.nic) {
            Icmp.error(input, p, 3, 0)
            return false
        }
        val out = if (nic == first.nic) first else second
        val packet = Ipv4.encode(p.source, p.destination, p.protocol, p.ttl - 1, p.payload)
        try {
            Network.unicast(out.nic, out.resolve(target), packet)
            return true
        } catch (failure: IOException) {
            Icmp.error(input, p, 3, 1)
            return false
        }
    }
}

public class Route internal constructor(public val network: Int, public val prefix: Int, public val nic: Int, public val gateway: Int)
