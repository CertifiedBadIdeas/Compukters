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

package ru.lazyhat.compukters.compiler.k2.engine.intrinsic

import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import ru.lazyhat.compukters.compiler.k2.engine.GuestPrimitive
import ru.lazyhat.compukters.platform.bundle.PlatformModuleId

object CanonicalTrustedIntrinsics {
    val terminal = PlatformCapabilityId("compukter", "terminal", 2)
    val stdio = PlatformCapabilityId("compukter", "stdio", 1)
    val process = PlatformCapabilityId("compukter", "process", 4)
    val filesystem = PlatformCapabilityId("compukter", "filesystem", 2)
    val compiler = PlatformCapabilityId("compukter", "compiler", 2)
    val redstone = PlatformCapabilityId("compukter", "redstone", 1)
    val sound = PlatformCapabilityId("compukter", "sound", 1)
    val display = PlatformCapabilityId("compukters", "display", 1)
    val droneDock = PlatformCapabilityId("compukters", "drone-dock", 1)
    val redstonePort = PlatformCapabilityId("compukters", "redstone-port", 1)
    val peripheral = PlatformCapabilityId("compukters", "peripheral", 1)
    val blockProbe = PlatformCapabilityId("compukters", "block-probe", 1)
    val manipulator = PlatformCapabilityId("compukters", "manipulator", 1)
    val cargo = PlatformCapabilityId("compukters", "cargo", 1)
    val drone = PlatformCapabilityId("compukters", "drone", 1)
    val keyboard = PlatformCapabilityId("compukters", "keyboard", 1)
    val network = PlatformCapabilityId("compukters", "network", 3)
    val commands = PlatformCapabilityId("compukters", "commands", 2)
    val timer = PlatformCapabilityId("compukter", "timer", 1)

    val executableCapabilities: Set<PlatformCapabilityId> =
        setOf(
            terminal,
            stdio,
            process,
            filesystem,
            compiler,
            redstone,
            redstonePort,
            droneDock,
            sound,
            display,
            peripheral,
            network,
            drone,
            blockProbe,
            manipulator,
            cargo,
            keyboard,
            timer,
            commands,
        )

    val registry: TrustedIntrinsicRegistry = TrustedIntrinsicRegistry.create(registrations())

    private fun registrations(): List<TrustedIntrinsicRegistration> =
        buildList {
            primitive("kotlin", "builtins", "kotlin", "Any.equals", "fun(Any?):Boolean")
            primitive("kotlin", "builtins", "kotlin", "Any.hashCode", "fun():Int")
            primitive("kotlin", "builtins", "kotlin", "Any.toString", "fun():String")
            primitive("kotlin", "builtins", "kotlin", "Array.<init>", "constructor(Int,(Int)->T)")
            primitive("kotlin", "builtins", "kotlin", "Array.get", "fun(Int):T")
            primitive("kotlin", "builtins", "kotlin", "Array.set", "fun(Int,T):Unit")
            primitive("kotlin", "builtins", "kotlin", "Array.iterator", "fun():Iterator<T>")
            primitive("kotlin", "builtins", "kotlin", "Array.size", "val():Int")
            primitive("kotlin", "builtins", "kotlin", "Boolean.compareTo", "fun(Boolean):Int")
            primitive("kotlin", "builtins", "kotlin", "Boolean.not", "fun():Boolean")
            primitive("kotlin", "builtins", "kotlin", "Char.compareTo", "fun(Char):Int")
            primitive("kotlin", "builtins", "kotlin", "Char.toInt", "fun():Int")
            GuestPrimitive.entries.forEach { primitive ->
                val name = primitive.sourceName
                val array = "${name}Array"
                val iterator = if (primitive.unsigned) "Iterator<$name>" else "${name}Iterator"
                primitive("kotlin", "builtins", "kotlin", "$array.<init>", "constructor(Int)")
                primitive("kotlin", "builtins", "kotlin", "$array.<init>", "constructor(Int,(Int)->$name)")
                primitive("kotlin", "builtins", "kotlin", "$array.get", "fun(Int):$name")
                primitive("kotlin", "builtins", "kotlin", "$array.set", "fun(Int,$name):Unit")
                primitive("kotlin", "builtins", "kotlin", "$array.size", "val():Int")
                primitive("kotlin", "builtins", "kotlin", "$array.iterator", "fun():$iterator")
                primitive("kotlin", "builtins", "kotlin", primitive.arrayFactory.removePrefix("kotlin."), "fun($name):$array")
            }
            primitive("kotlin", "builtins", "kotlin", "Comparable.compareTo", "fun(T):Int")
            primitive("kotlin", "builtins", "kotlin", "Enum.compareTo", "fun(E):Int")
            primitive("kotlin", "builtins", "kotlin", "Enum.name", "val():String")
            primitive("kotlin", "builtins", "kotlin", "Enum.ordinal", "val():Int")
            primitive("kotlin", "builtins", "kotlin", "Enum.<init>", "constructor()")
            primitive("kotlin", "builtins", "kotlin", "Throwable.<init>", "constructor(String?)")
            primitive("kotlin", "builtins", "kotlin", "Throwable.<init>", "constructor(String?,Throwable?)")
            primitive("kotlin", "builtins", "kotlin", "Throwable.message", "val():String?")
            primitive("kotlin", "builtins", "kotlin", "Throwable.cause", "val():Throwable?")
            primitive("kotlin", "builtins", "kotlin", "Function0.invoke", "fun():R")
            primitive("kotlin", "builtins", "kotlin", "Function1.invoke", "fun(P1):R")
            primitive("kotlin", "builtins", "kotlin", "Function2.invoke", "fun(P1,P2):R")
            primitive("stdlib", "core", "kotlin.collections", "listOf", "fun(T):List<T>")
            primitive("stdlib", "core", "kotlin.collections", "mutableListOf", "fun(T):MutableList<T>")
            primitive("stdlib", "core", "kotlin.collections", "arrayListOf", "fun(T):ArrayList<T>")
            primitive("stdlib", "core", "kotlin.collections", "emptyList", "fun():List<T>")
            primitive("stdlib", "core", "kotlin.collections", "mapOf", "fun(Pair<K,V>):Map<K,V>")
            primitive("stdlib", "core", "kotlin.collections", "mutableMapOf", "fun(Pair<K,V>):MutableMap<K,V>")
            primitive("stdlib", "core", "kotlin.collections", "setOf", "fun(T):Set<T>")
            primitive("stdlib", "core", "kotlin.collections", "mutableSetOf", "fun(T):MutableSet<T>")
            primitive("stdlib", "core", "kotlin.sequences", "sequenceCache", "fun():SequenceCache<T>")
            GuestPrimitive.entries.filter { it.numeric }.forEach { owner ->
                GuestPrimitive.entries.filter { it.numeric && it.unsigned == owner.unsigned }.forEach { operand ->
                    primitive("kotlin", "builtins", "kotlin", "${owner.sourceName}.compareTo", "fun(${operand.sourceName}):Int")
                    val result = GuestPrimitive.promote(listOf(owner, operand)).sourceName
                    listOf("plus", "minus", "times", "div", "rem").forEach { operation ->
                        primitive("kotlin", "builtins", "kotlin", "${owner.sourceName}.$operation", "fun(${operand.sourceName}):$result")
                    }
                }
                if (!owner.unsigned) {
                    val result = GuestPrimitive.promote(listOf(owner)).sourceName
                    listOf("unaryPlus", "unaryMinus").forEach { operation ->
                        primitive("kotlin", "builtins", "kotlin", "${owner.sourceName}.$operation", "fun():$result")
                    }
                }
                listOf("inc", "dec").forEach { operation ->
                    primitive("kotlin", "builtins", "kotlin", "${owner.sourceName}.$operation", "fun():${owner.sourceName}")
                }
                if (owner in setOf(GuestPrimitive.INT, GuestPrimitive.LONG) || owner.unsigned) {
                    listOf("and", "or", "xor").forEach { operation ->
                        primitive(
                            "kotlin",
                            "builtins",
                            "kotlin",
                            "${owner.sourceName}.$operation",
                            "fun(${owner.sourceName}):${owner.sourceName}",
                        )
                    }
                    primitive("kotlin", "builtins", "kotlin", "${owner.sourceName}.inv", "fun():${owner.sourceName}")
                }
                if (owner in setOf(GuestPrimitive.INT, GuestPrimitive.LONG, GuestPrimitive.UINT, GuestPrimitive.ULONG)) {
                    (listOf("shl", "shr") + if (owner.unsigned) emptyList() else listOf("ushr")).forEach { operation ->
                        primitive("kotlin", "builtins", "kotlin", "${owner.sourceName}.$operation", "fun(Int):${owner.sourceName}")
                    }
                }
                val conversions =
                    GuestPrimitive.entries.filter {
                        it != GuestPrimitive.BOOLEAN && !(owner.unsigned && it == GuestPrimitive.CHAR)
                    }
                conversions.forEach { target ->
                    primitive("kotlin", "builtins", "kotlin", "${owner.sourceName}.to${target.sourceName}", "fun():${target.sourceName}")
                }
            }
            listOf("and", "or", "xor").forEach { operation ->
                primitive("kotlin", "builtins", "kotlin", "Boolean.$operation", "fun(Boolean):Boolean")
            }
            primitive("kotlin", "builtins", "kotlin", "Char.code", "val():Int")
            primitive("kotlin", "builtins", "kotlin", "Char.plus", "fun(Int):Char")
            primitive("kotlin", "builtins", "kotlin", "Char.minus", "fun(Int):Char")
            primitive("kotlin", "builtins", "kotlin", "Char.minus", "fun(Char):Int")
            listOf("inc", "dec").forEach { operation -> primitive("kotlin", "builtins", "kotlin", "Char.$operation", "fun():Char") }
            listOf("Float", "Double").forEach { owner ->
                listOf("POSITIVE_INFINITY", "NEGATIVE_INFINITY", "NaN").forEach { name ->
                    primitive("kotlin", "builtins", "kotlin", "$owner.Companion.$name", "val():$owner")
                }
            }
            primitive("kotlin", "builtins", "kotlin", "String.<init>", "constructor()")
            primitive("kotlin", "builtins", "kotlin", "String.<init>", "constructor(CharArray)")
            primitive("kotlin", "builtins", "kotlin", "String.<init>", "constructor(CharArray,Int,Int)")
            primitive("kotlin", "builtins", "kotlin", "String.compareTo", "fun(String):Int")
            primitive("kotlin", "builtins", "kotlin", "String.get", "fun(Int):Char")
            primitive("kotlin", "builtins", "kotlin", "String.length", "val():Int")
            primitive("kotlin", "builtins", "kotlin", "String.plus", "fun(Any?):String")
            primitive("kotlin", "builtins", "kotlin", "String.substring", "fun(Int,Int):String")
            primitive("kotlin", "builtins", "kotlin", "String.subSequence", "fun(Int,Int):String")
            primitive("kotlin", "builtins", "kotlin", "Unit.toString", "fun():String")
            primitive("kotlin", "builtins", "kotlin", "arrayOf", "fun(T):Array<T>")
            primitive("kotlin", "builtins", "kotlin", "arrayOfNulls", "fun(Int):Array<T?>")
            primitive("kotlin", "builtins", "kotlin", "toString", "fun(T?.):String")
            (GuestPrimitive.entries.map { "${it.sourceName}Array" } + "Array<T>").forEach { array ->
                primitive("kotlin", "builtins", "kotlin.collections", "copyOf", "fun($array.):$array")
                primitive(
                    "kotlin",
                    "builtins",
                    "kotlin.collections",
                    "copyOf",
                    "fun($array.Int):${if (array == "Array<T>") "Array<T?>" else array}",
                )
                primitive("kotlin", "builtins", "kotlin.collections", "copyInto", "fun($array.$array,Int,Int,Int):$array")
            }
            primitive(
                "kotlin",
                "builtins",
                "kotlin.collections",
                "copyOfRange",
                "fun(Array<T>.Int,Int):Array<T>",
            )
            primitive(
                "kotlin",
                "builtins",
                "kotlin.text",
                "concatToString",
                "fun(CharArray.Int,Int):String",
            )
            primitive("stdlib", "core", "kotlin", "emptyArray", "fun():Array<T>")
            primitive("stdlib", "core", "kotlin.math", "matrixTransposePrimitive", "fun(Matrix4f):Matrix4f")
            primitive("stdlib", "core", "kotlin.math", "matrixMultiplyPrimitive", "fun(Matrix4f,Matrix4f):Matrix4f")
            primitive("stdlib", "core", "kotlin.math", "matrixVectorPrimitive", "fun(Matrix4f,Vector4f):Vector4f")
            primitive("stdlib", "core", "kotlin.math", "matrixPointPrimitive", "fun(Matrix4f,Vector3f):Vector4f")
            primitive("stdlib", "core", "kotlin.math", "matrixDirectionPrimitive", "fun(Matrix4f,Vector3f):Vector4f")
            primitive("stdlib", "core", "kotlin.math", "matrix3fTransposePrimitive", "fun(Matrix3f):Matrix3f")
            primitive("stdlib", "core", "kotlin.math", "matrix3fMultiplyPrimitive", "fun(Matrix3f,Matrix3f):Matrix3f")
            primitive("stdlib", "core", "kotlin.math", "matrix3fVectorPrimitive", "fun(Matrix3f,Vector3f):Vector3f")
            primitive("stdlib", "core", "kotlin.math", "matrix3dTransposePrimitive", "fun(Matrix3d):Matrix3d")
            primitive("stdlib", "core", "kotlin.math", "matrix3dMultiplyPrimitive", "fun(Matrix3d,Matrix3d):Matrix3d")
            primitive("stdlib", "core", "kotlin.math", "matrix3dVectorPrimitive", "fun(Matrix3d,Vector3d):Vector3d")
            primitive("stdlib", "core", "kotlin.math", "matrix4dTransposePrimitive", "fun(Matrix4d):Matrix4d")
            primitive("stdlib", "core", "kotlin.math", "matrix4dMultiplyPrimitive", "fun(Matrix4d,Matrix4d):Matrix4d")
            primitive("stdlib", "core", "kotlin.math", "matrix4dVectorPrimitive", "fun(Matrix4d,Vector4d):Vector4d")
            primitive("stdlib", "core", "kotlin.math", "matrix4dPointPrimitive", "fun(Matrix4d,Vector3d):Vector4d")
            primitive("stdlib", "core", "kotlin.math", "matrix4dDirectionPrimitive", "fun(Matrix4d,Vector3d):Vector4d")
            listOf("Float", "Double").forEach { type ->
                listOf(
                    "sin",
                    "cos",
                    "tan",
                    "asin",
                    "acos",
                    "atan",
                    "sinh",
                    "cosh",
                    "tanh",
                    "asinh",
                    "acosh",
                    "atanh",
                    "sqrt",
                    "cbrt",
                    "exp",
                    "expm1",
                    "ln",
                    "log10",
                    "log2",
                    "ln1p",
                    "ceil",
                    "floor",
                    "truncate",
                    "round",
                    "abs",
                    "sign",
                ).forEach { operation ->
                    primitive("stdlib", "core", "kotlin.math", "${operation}Primitive", "fun($type):$type")
                }
                listOf("atan2", "hypot", "min", "max").forEach { operation ->
                    primitive("stdlib", "core", "kotlin.math", "${operation}Primitive", "fun($type,$type):$type")
                }
                listOf("pow", "IEEErem", "withSign", "nextTowards").forEach { operation ->
                    primitive("stdlib", "core", "kotlin.math", "${operation}Primitive", "fun($type,$type):$type")
                }
                listOf("nextUp", "nextDown").forEach { operation ->
                    primitive("stdlib", "core", "kotlin.math", "${operation}Primitive", "fun($type):$type")
                }
                primitive("stdlib", "core", "kotlin.math", "ulpPrimitive", "fun($type):$type")
            }

            primitive("compukter", "core", "compukter.concurrent", "Task.join", "fun():Unit")
            primitive(
                "compukter",
                "core",
                "compukter.concurrent",
                "Tasks.launch",
                "fun(()->Unit):Task",
            )
            capability(
                "compukter",
                "core",
                "compukter.concurrent",
                "TimerBindings.sleepTicks",
                "fun(Int):Unit",
                timer,
                0u,
                true,
            )

            capability(
                "compukter",
                "core",
                "compukter.compiler",
                "CompilerBindings.compile",
                "fun(String,String):String",
                compiler,
                0u,
                true,
            )
            capability("compukter", "core", "compukter.process", "ProcessBindings.run", "fun(String,String):Int", process, 0u, true)
            capability("compukter", "core", "compukter.process", "ProcessBindings.exec", "fun(String,String):Int", process, 3u, true)
            capability("compukter", "core", "compukter.process", "ProcessBindings.takeFailureDiagnostic", "fun():String", process, 1u)
            capability(
                "compukter",
                "core",
                "compukter.process",
                "ProcessBindings.exit",
                "fun(Int):Nothing",
                process,
                2u,
                terminalCall = true,
            )

            listOf(
                Triple("spawn", "fun(String,String):Int", true),
                Triple("foreground", "fun(String,String):Int", true),
                Triple("pid", "fun():Int", false),
                Triple("status", "fun(Int):Int", false),
                Triple("kill", "fun(Int):Boolean", false),
                Triple("log", "fun(Int):String", false),
                Triple("bind", "fun(String):Boolean", false),
                Triple("lookup", "fun(String):Int", false),
                Triple("send", "fun(Int,ByteArray):Boolean", false),
                Triple("receive", "fun(Boolean):ByteArray", true),
                Triple("parent", "fun():Int", false),
                Triple("endpoints", "fun():String", false),
                Triple("processes", "fun():String", false),
                Triple("terminate", "fun(Int):Boolean", false),
                Triple("stopping", "fun():Boolean", false),
            ).forEachIndexed { index, (name, signature, blocking) ->
                capability(
                    "compukter",
                    "core",
                    "compukter.process",
                    "ProcessBindings.$name",
                    signature,
                    process,
                    index.toUInt() + 4u,
                    blocking,
                )
            }

            listOf(
                Triple("input", "fun(Int):Int", false),
                Triple("awaitInputChange", "fun(Int):Int", true),
                Triple("awaitInput", "fun(Int,Int):Int", true),
                Triple("awaitAtLeastInput", "fun(Int,Int):Int", true),
                Triple("awaitAtMostInput", "fun(Int,Int):Int", true),
                Triple("outputs", "fun():Int", false),
                Triple("setOutput", "fun(Int,Int):Unit", true),
                Triple("setOutputs", "fun(Int):Unit", true),
            ).forEachIndexed { operation, (name, signature, blocking) ->
                capability(
                    "compukter",
                    "core",
                    "compukter.redstone",
                    "RedstoneBindings.$name",
                    signature,
                    redstone,
                    operation.toUInt(),
                    blocking,
                )
            }

            capability(
                "compukter",
                "core",
                "compukter.sound",
                "SoundBindings.beep",
                "fun(Int,Int):Boolean",
                sound,
                0u,
                true,
            )

            listOf(
                Triple("acquireSide", "fun(Int):Int", 0u),
                Triple("acquireNamed", "fun(String):Int", 1u),
                Triple("writeAt", "fun(Int,Int,Int,String):Unit", 2u),
                Triple("clear", "fun(Int):Unit", 3u),
                Triple("width", "fun(Int):Int", 4u),
                Triple("height", "fun(Int):Int", 5u),
                Triple("mode", "fun(Int):Int", 6u),
                Triple("setMode", "fun(Int,Int):Unit", 7u),
                Triple("fill", "fun(Int,Int):Unit", 8u),
                Triple("pixel", "fun(Int,Int,Int,Int):Unit", 9u),
                Triple("line", "fun(Int,Int,Int,Int,Int,Int):Unit", 10u),
                Triple("fillRect", "fun(Int,Int,Int,Int,Int,Int):Unit", 11u),
                Triple("text", "fun(Int,Int,Int,String,Int,Int):Unit", 12u),
                Triple("imageRow", "fun(Int,Int,Int,String):Unit", 13u),
                Triple("beginFrame", "fun(Int):Unit", 14u),
                Triple("commitFrame", "fun(Int):Unit", 15u),
                Triple("abortFrame", "fun(Int):Unit", 16u),
                Triple("pollClick", "fun(Int):ByteArray", 17u),
                Triple("pollPointer", "fun(Int):ByteArray", 18u),
                Triple("lineClipped", "fun(Int,Int,Int,Int,Int,Int,Int,Int,Int,Int):Unit", 19u),
                Triple("textClipped", "fun(Int,Int,Int,String,Int,Int,Int,Int,Int,Int):Unit", 20u),
                Triple("rasterBatch", "fun(Int,ByteArray):Unit", 21u),
                Triple("setOpacity", "fun(Int,Int):Unit", 22u),
            ).forEach { (name, signature, operation) ->
                capability(
                    "compukter",
                    "core",
                    "compukter.display",
                    "DisplayBindings.$name",
                    signature,
                    display,
                    operation,
                    true,
                )
            }

            listOf(
                Triple("input", "fun(Int,Int):Int", 0u),
                Triple("setOutput", "fun(Int,Int,Int):Unit", 1u),
                Triple("awaitChange", "fun(Int,Int):Int", 2u),
                Triple("awaitLevel", "fun(Int,Int,Int,Int):Int", 3u),
                Triple("close", "fun(Int):Unit", 4u),
                Triple("setAllOutput", "fun(Int,Int):Unit", 5u),
            ).forEach { (name, signature, operation) ->
                capability(
                    "compukter",
                    "core",
                    "compukter.redstone",
                    "RedstonePortBindings.$name",
                    signature,
                    redstonePort,
                    operation,
                    true,
                )
            }

            capability("compukter", "core", "compukter.commands", "CommandBindings.submit", "fun(ByteArray):ByteArray", commands, 0u, true)

            listOf(
                Triple("status", "fun(Int):String", 0u),
                Triple("launch", "fun(Int,String):Int", 1u),
                Triple("recover", "fun(Int,String):Int", 2u),
                Triple("close", "fun(Int):Unit", 3u),
                Triple("deploy", "fun(Int,String,String,String):Int", 4u),
                Triple("launchAt", "fun(Int,String,Int):Int", 5u),
            ).forEach { (name, signature, operation) ->
                capability("compukter", "core", "compukter.drone", "DockBindings.$name", signature, droneDock, operation, true)
            }

            listOf(
                Triple("count", "fun(Int):Int", 0u),
                Triple("item", "fun(Int):String", 1u),
                Triple("transfer", "fun(Int,Int,Int,Int):Int", 2u),
                Triple("inspect", "fun(Int):String", 3u),
            ).forEach { (name, signature, operation) ->
                capability("compukter", "core", "compukter.drone", "CargoBindings.$name", signature, cargo, operation, true)
            }
            capability("compukter", "core", "compukter.drone", "ArmBindings.register", "fun(String):Int", manipulator, 3u, true)
            capability("compukter", "core", "compukter.drone", "ArmBindings.closePolicy", "fun(Int):Int", manipulator, 4u, true)
            capability("compukter", "core", "compukter.drone", "ArmBindings.mine", "fun(Int,Int,Int):Int", manipulator, 5u, true)
            capability("compukter", "core", "compukter.drone", "ArmBindings.collect", "fun(Int,Int):Int", manipulator, 6u, true)
            capability("compukter", "core", "compukter.drone", "ArmBindings.probe", "fun():Int", manipulator, 0u, true)
            capability("compukter", "core", "compukter.drone", "ArmBindings.release", "fun():Int", manipulator, 2u, true)
            capability("compukter", "core", "compukter.drone", "ArmBindings.click", "fun(Int,Int,Int,Int,Int):Int", manipulator, 1u, true)
            capability("compukter", "core", "compukter.drone", "Probe.detect", "fun(Int):String", blockProbe, 0u, true)
            capability("compukter", "core", "compukter.drone", "Probe.inspect", "fun(Int):String", blockProbe, 1u, true)
            capability("compukter", "core", "compukter.drone", "Drive.command", "fun(Int):Int", drone, 0u, true)

            listOf(
                Triple("open", "fun(Long):Int", 0u),
                Triple("snapshot", "fun(Int):ByteArray", 1u),
                Triple("close", "fun(Int):Unit", 2u),
            ).forEach { (name, signature, operation) ->
                capability("compukter", "core", "compukter.input", "KeyboardBindings.$name", signature, keyboard, operation, true)
            }

            listOf(
                Triple("connected", "fun():Boolean", 0u),
                Triple("send", "fun(ByteArray):Unit", 1u),
                Triple("receive", "fun():ByteArray", 2u),
                Triple("address", "fun():Long", 3u),
                Triple("read", "fun(Int,Int,Boolean):ByteArray", 4u),
                Triple("mac", "fun(Int):Long", 5u),
                Triple("tick", "fun():Long", 6u),
                Triple("generation", "fun(Int):Long", 7u),
                Triple("write", "fun(Int,ByteArray):Unit", 8u),
                Triple("readOrMessage", "fun(Int,Int):ByteArray", 9u),
                Triple("awaitMessage", "fun(Int,Int):Int", 10u),
                Triple("radio", "fun(Int):Int", 11u),
                Triple("awaitEvents", "fun(Int,Long,Long,Long,Long):Int", 12u),
                Triple("enqueue", "fun(Int,ByteArray):Unit", 13u),
                Triple("installedMask", "fun():Int", 14u),
                Triple("radioAt", "fun(Int,Int):Int", 15u),
                Triple("awaitInterfaces", "fun(Int,Long,ByteArray):Int", 16u),
            ).forEach { (name, signature, operation) ->
                capability("compukter", "core", "compukter.network", "NetworkBindings.$name", signature, network, operation, true)
            }

            listOf(
                Triple("openSnapshot", "fun(String):Int", 0u),
                Triple("snapshotSize", "fun(Int):Int", 1u),
                Triple("snapshotGet", "fun(Int,Int):Int", 2u),
                Triple("closeSnapshot", "fun(Int):Unit", 3u),
                Triple("at", "fun(String,Int):Int", 4u),
                Triple("named", "fun(String,String):Int", 5u),
            ).forEach { (name, signature, operation) ->
                capability("compukter", "core", "compukter.peripheral", "PeripheralBindings.$name", signature, peripheral, operation, true)
            }

            listOf(
                Triple("validate", "fun(String):Int", 0u),
                Triple("stat", "fun(String):ByteArray", 1u),
                Triple("openRead", "fun(String):Int", 2u),
                Triple("read", "fun(Int,Int):ByteArray", 3u),
                Triple("size", "fun(Int):Int", 4u),
                Triple("openWrite", "fun(String):Int", 5u),
                Triple("write", "fun(Int,ByteArray):Int", 6u),
                Triple("commit", "fun(Int):Int", 7u),
                Triple("close", "fun(Int):Int", 8u),
                Triple("openDirectory", "fun(String):Int", 9u),
                Triple("nextEntry", "fun(Int):String", 10u),
                Triple("createDirectory", "fun(String):Int", 11u),
                Triple("delete", "fun(String):Int", 12u),
                Triple("openMove", "fun(String):Int", 13u),
                Triple("move", "fun(Int,String,Boolean):Int", 14u),
            ).forEach { (name, signature, operation) ->
                capability("compukter", "core", "compukter.filesystem", "FileSystemBindings.$name", signature, filesystem, operation)
            }

            capability("compukter", "core", "compukter.io", "Stderr.write", "fun(String):Unit", stdio, 2u)
            capability("compukter", "core", "compukter.io", "StdioBindings.write", "fun(String):Unit", stdio, 1u)
            val terminalOperations =
                listOf(
                    Triple("write", "fun(String):Unit", false),
                    Triple("erasePrevious", "fun():Unit", false),
                    Triple("clear", "fun():Unit", false),
                    Triple("awaitEvent", "fun():Int", true),
                    Triple("eventText", "fun():String", false),
                    Triple("eventKey", "fun():Int", false),
                    Triple("eventAction", "fun():Int", false),
                    Triple("eventModifiers", "fun():Int", false),
                    Triple("finishEvent", "fun():Unit", false),
                    Triple("setCursor", "fun(Int,Int):Unit", false),
                    Triple("setCursorVisible", "fun(Boolean):Unit", false),
                    Triple("setColors", "fun(Int,Int):Unit", false),
                    Triple("writeAt", "fun(Int,Int,String):Unit", false),
                    Triple("fill", "fun(Int,Int,Int,Int,Char):Unit", false),
                    Triple("cursorX", "fun():Int", false),
                    Triple("cursorY", "fun():Int", false),
                    Triple("width", "fun():Int", false),
                    Triple("height", "fun():Int", false),
                    Triple("awaitSubmittedLineEvent", "fun(Int):Int", true),
                    Triple("writeChar", "fun(Char):Unit", false),
                    Triple("writeCharAt", "fun(Int,Int,Char):Unit", false),
                    Triple("writeRange", "fun(CharArray,Int,Int):Unit", false),
                    Triple("writeRangeAt", "fun(Int,Int,CharArray,Int,Int):Unit", false),
                )
            terminalOperations.forEachIndexed { operation, (name, signature, blocking) ->
                capability(
                    "compukter",
                    "core",
                    "compukter.terminal",
                    "TerminalBindings.$name",
                    signature,
                    terminal,
                    operation.toUInt(),
                    blocking,
                )
            }
            capability("compukter", "core", "kotlin.io", "readln", "fun():String", stdio, 0u, true)
        }

    private fun MutableList<TrustedIntrinsicRegistration>.primitive(
        namespace: String,
        module: String,
        packageName: String,
        path: String,
        signature: String,
    ) = register(namespace, module, packageName, path, signature, CompilerPrimitiveHandler("$packageName.$path"))

    private fun MutableList<TrustedIntrinsicRegistration>.capability(
        namespace: String,
        module: String,
        packageName: String,
        path: String,
        signature: String,
        capability: PlatformCapabilityId,
        operation: UInt,
        blocking: Boolean = false,
        terminalCall: Boolean = false,
    ) = register(
        namespace,
        module,
        packageName,
        path,
        signature,
        CapabilityOperationHandler(
            capability,
            operation,
            if (blocking) IntrinsicBlockingMode.VM_TASK else IntrinsicBlockingMode.NONE,
            terminalCall,
        ),
    )

    private fun MutableList<TrustedIntrinsicRegistration>.register(
        namespace: String,
        module: String,
        packageName: String,
        path: String,
        signature: String,
        handler: TrustedIntrinsicHandler,
    ) {
        val parts = path.split('.')
        val callable = parts.last()
        val callableName = if (callable.startsWith('<')) Name.special(callable) else Name.identifier(callable)
        val className = parts.dropLast(1).joinToString(".").takeIf(String::isNotEmpty)
        add(
            TrustedIntrinsicRegistration(
                TrustedIntrinsicKey(
                    PlatformModuleId(namespace, module),
                    if (className == null) {
                        CallableId(FqName(packageName), callableName)
                    } else {
                        CallableId(FqName(packageName), FqName(className), callableName)
                    },
                    CanonicalCallableSignature(signature),
                ),
                handler,
            ),
        )
    }
}
