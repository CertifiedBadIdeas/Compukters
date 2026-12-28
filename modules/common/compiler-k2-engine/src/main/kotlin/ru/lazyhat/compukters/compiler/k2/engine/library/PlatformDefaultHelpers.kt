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

package ru.lazyhat.compukters.compiler.k2.engine.library

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetEnumValue
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.impl.IrGetValueImpl
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.util.file
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.parentAsClass
import org.jetbrains.kotlin.ir.util.patchDeclarationParents
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.name.Name
import ru.lazyhat.compukters.compiler.k2.engine.canonicalPlatformSignature
import ru.lazyhat.compukters.platform.bundle.PlatformDefaultArgument
import ru.lazyhat.compukters.platform.bundle.PlatformMetadataCodec
import ru.lazyhat.compukters.platform.k2.build.CompiledPlatformMetadata

/** Run after source specialization and FIR serialization so helpers never enter the Kotlin API. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class PlatformDefaultHelpers(
    private val context: IrPluginContext,
) {
    val functions = mutableListOf<IrSimpleFunction>()

    fun resolve(
        metadata: CompiledPlatformMetadata,
        ir: IrModuleFragment,
        sourcePaths: Set<String>,
    ): CompiledPlatformMetadata {
        val candidates =
            metadata.declarations
                .filter { declaration ->
                    !declaration.trustedExternal && declaration.identity !in metadata.sourceDeclarations &&
                        declaration.defaultArguments.any {
                            it == PlatformDefaultArgument.SourceExpression || it is PlatformDefaultArgument.EnumEntry
                        }
                }.toSet()
        if (candidates.isEmpty()) return metadata
        // Source paths and declaration ends distinguish overloads even if the types use aliases.
        val paths = candidates.mapTo(mutableSetOf()) { it.sourcePath }
        val owners = mutableMapOf<Pair<String, Int>, IrFunction>()
        ir.files.forEach { file ->
            val path = matchPlatformSourcePath(file.fileEntry.name, sourcePaths)
            if (path !in paths) return@forEach
            file.accept(
                object : IrVisitorVoid() {
                    override fun visitElement(element: IrElement) {
                        element.acceptChildren(this, null)
                    }

                    override fun visitFunction(declaration: IrFunction) {
                        if (declaration.parameters.any { it.defaultValue != null }) {
                            owners[path to declaration.endOffset] = declaration
                        }
                    }
                },
                null,
            )
        }
        val declarations =
            metadata.declarations.mapIndexed { ordinal, declaration ->
                if (declaration !in candidates) return@mapIndexed declaration
                val owner =
                    requireNotNull(owners[declaration.sourcePath to declaration.endUtf16]) {
                        "missing IR for defaults of ${declaration.identity}"
                    }
                val parameters = owner.parameters.takeLast(declaration.defaultArguments.size)
                val bindings = parameters.withIndex().associateTo(mutableMapOf<IrValueSymbol, Int>()) { (i, p) -> p.symbol to i }
                val dispatch = parameters.indexOfFirst { it.kind == IrParameterKind.DispatchReceiver }
                if (dispatch >= 0) bindings[requireNotNull(owner.parentAsClass.thisReceiver).symbol] = dispatch
                val module = declaration.module
                val arguments =
                    declaration.defaultArguments.mapIndexed { index, argument ->
                        if (argument == PlatformDefaultArgument.SourceExpression || argument is PlatformDefaultArgument.EnumEntry) {
                            val name = "\$default\$${module.namespace}\$${module.name}\$${ordinal}\$$index"
                            lower(owner, parameters, bindings, index, name, argument)
                        } else {
                            argument
                        }
                    }
                declaration.copy(defaultArguments = arguments)
            }
        val decoded = PlatformMetadataCodec.decode(metadata.metadata)
        return metadata.copy(
            declarations = declarations,
            metadata = PlatformMetadataCodec.encode(decoded.copy(declarations = declarations)),
        )
    }

    private fun lower(
        owner: IrFunction,
        parameters: List<IrValueParameter>,
        bindings: Map<IrValueSymbol, Int>,
        index: Int,
        helperName: String,
        argument: PlatformDefaultArgument,
    ): PlatformDefaultArgument {
        val parameter = parameters[index]
        val body = requireNotNull(parameter.defaultValue)
        val expression = body.expression
        if (expression is IrGetEnumValue && argument is PlatformDefaultArgument.EnumEntry) return argument

        if (expression is IrGetValue && expression.type == parameter.type) {
            bindings[expression.symbol]?.let { return PlatformDefaultArgument.Parameter(it) }
        }
        val used = sortedSetOf<Int>()
        expression.accept(
            object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) {
                    element.acceptChildren(this, null)
                }

                override fun visitGetValue(expression: IrGetValue) {
                    bindings[expression.symbol]?.let(used::add)
                }
            },
            null,
        )
        require(used.all { it < index }) { "default cannot depend on a later parameter of ${owner.name}" }
        val helper =
            context.irFactory
                .buildFun {
                    name = Name.identifier(helperName)
                    startOffset = expression.startOffset
                    endOffset = expression.endOffset
                    visibility = DescriptorVisibilities.PRIVATE
                    returnType = parameter.type
                }.apply { parent = owner.file }
        val inputs = used.associateWith { i -> helper.addValueParameter("arg$i", parameters[i].type) }
        val remap =
            object : IrElementTransformerVoid() {
                override fun visitGetValue(expression: IrGetValue): IrExpression {
                    val input = bindings[expression.symbol]?.let(inputs::get) ?: return expression
                    return IrGetValueImpl(expression.startOffset, expression.endOffset, input.symbol, expression.origin)
                }
            }
        helper.body =
            DeclarationIrBuilder(context, helper.symbol, expression.startOffset, expression.endOffset).irBlockBody {
                +irReturn(expression.transform(remap, null))
            }
        helper.patchDeclarationParents(owner.file)
        val builder = DeclarationIrBuilder(context, owner.symbol, expression.startOffset, expression.endOffset)
        // Intra-library calls must use the same body as imported calls, including private accesses.
        body.expression =
            builder.irCall(helper.symbol).apply {
                used.forEachIndexed { slot, i -> arguments[slot] = builder.irGet(parameters[i]) }
            }
        functions += helper
        val export =
            platformFunctionExportName(
                requireNotNull(helper.fqNameWhenAvailable).asString(),
                helper.canonicalPlatformSignature(),
            )
        return PlatformDefaultArgument.Computed(export, used.toList())
    }
}
