package com.nekolaska.compiler

import com.nekolaska.language.ModernLua
import com.nekolaska.language.SemanticType

/** Unit-local static evidence. Neither declarations nor inference guarantee a runtime tag. */
class BoundTypeFacts private constructor(
    val declarations: Map<Int, Declaration>,
    val stableTypes: Map<Int, SemanticType>,
    /** Original UTF-16 return annotation markers, never value symbols. */
    val returnContracts: Map<Int, SemanticType>,
    /** Keyed by spelling in this unit. Local offsets only have meaning within this unit. */
    val namedTypes: Map<String, Reference>
) {
    data class Declaration(val type: SemanticType, val range: IntRange)
    sealed interface Reference
    data class Local(val offset: Int, val exported: Boolean) : Reference
    data class Imported(val module: String, val name: String) : Reference

    // Only explicit, non-null numeric declarations may request a guarded fast path.
    internal val numericHints = buildMap {
        for ((symbol, declaration) in declarations) when ((declaration.type as? SemanticType.Named)?.name) {
            "integer" -> put(symbol, NumericHint.INTEGER)
            "float" -> put(symbol, NumericHint.FLOAT)
        }
    }

    fun typeOf(symbol: Int): SemanticType = declarations[symbol]?.type ?: stableTypes[symbol] ?: SemanticType.Unknown

    // Query the bound node directly. Synthetic nodes may share a span, and no second
    // expression index needs to keep removed bodies alive after partitioning.
    fun typeOf(value: Value): SemanticType = when (value) {
        is Value.Read -> typeOf(value.symbol)
        is Value.Constant -> when (value.kind) {
            ValueKind.NIL -> SemanticType.Nil
            ValueKind.BOOLEAN -> boolean
            ValueKind.INTEGER -> integer
            ValueKind.STRING -> string
            ValueKind.FLOAT -> float
            ValueKind.DYNAMIC -> SemanticType.Unknown
        }
        is Value.Interpolate -> string
        is Value.Not -> boolean
        is Value.TableValue -> table
        is Value.Lambda -> function
        else -> SemanticType.Unknown
    }

    internal companion object {
        private val boolean = SemanticType.of("boolean")
        private val integer = SemanticType.of("integer")
        private val float = SemanticType.of("float")
        private val string = SemanticType.of("string")
        private val table = SemanticType.of("table")
        private val function = SemanticType.of("function")
        val EMPTY = BoundTypeFacts(emptyMap(), emptyMap(), emptyMap(), emptyMap())

        private fun references(parsed: ModernLua.Parsed): Map<String, Reference> {
            if (parsed.shapeNames.isEmpty() && parsed.typeImports.isEmpty()) return emptyMap()
            return buildMap {
                for ((name, token) in parsed.shapeNames) {
                    put(name, Local(parsed.tokens[token].start, name in parsed.exportedTypes))
                }
                for ((alias, target) in parsed.typeImports) put(alias, Imported(target.module, target.name))
            }
        }

        fun from(result: ModernLua.Result?): BoundTypeFacts {
            val parsed = result?.parsed ?: return EMPTY
            val names = references(parsed)
            if (names.isEmpty() && result.annotations.isEmpty() && result.stableTypes.isEmpty() &&
                parsed.returnContracts.isEmpty()) return EMPTY
            val declarations = buildMap {
                for (annotation in result.annotations) {
                    put(annotation.offset, Declaration(annotation.semanticType, annotation.range))
                }
            }
            return BoundTypeFacts(declarations, result.stableTypes, parsed.returnContracts, names)
        }
    }
}
