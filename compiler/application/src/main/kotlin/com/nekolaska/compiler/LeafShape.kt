package com.nekolaska.compiler

/** Proof shared by VM partitioning and primitive method generation. No inferred
 * parameter types are assumed here. The generated methods guard concrete values. */
enum class LeafShape {
    NUMERIC, FLOATING, BOOLEAN;

    /** Each expression depends on a subset of the four guarded parameters.
     * A floating literal or division forces a floating result independently of
     * those inputs. Preserve integer wrapping until the first widening operation. */
    class Proof internal constructor(val shape: LeafShape, private val masks: Map<Value, Int>) {
        fun floating(value: Value, floatParameters: Int): Boolean =
            masks.getValue(value) and (ALWAYS_FLOAT or floatParameters) != 0
    }

    companion object {
        private const val ALWAYS_FLOAT = 1 shl 4
        @JvmStatic fun of(parameters: List<Int>, body: List<Statement>): LeafShape? =
            prove(parameters, body)?.shape

        @JvmStatic fun prove(parameters: List<Int>, body: List<Statement>): Proof? {
            if (parameters.size !in 1..4 || body.size !in 1..4) return null
            val result = (body.last() as? Statement.Exit)?.values?.singleOrNull() ?: return null
            if (body.size == 1 && result is Value.Not && result.operand is Value.Read &&
                result.operand.symbol in parameters) return Proof(BOOLEAN, emptyMap())

            val symbols = mutableMapOf<Int, Int>()
            parameters.forEachIndexed { index, symbol -> symbols[symbol] = 1 shl index }
            val types = java.util.IdentityHashMap<Value, Int>()
            var operations = 0
            fun numeric(v: Value, depth: Int): Int? {
                val fact = when (v) {
                    is Value.Read -> symbols[v.symbol] ?: return null
                    is Value.Constant -> when (v.kind) {
                        ValueKind.INTEGER -> 0
                        ValueKind.FLOAT -> ALWAYS_FLOAT
                        else -> return null
                    }
                    is Value.Negate -> {
                        if (depth == 0 || ++operations > 24) return null
                        numeric(v.operand, depth - 1) ?: return null
                    }
                    is Value.Binary -> {
                        if (depth == 0 || ++operations > 24) return null
                        val a = numeric(v.left, depth - 1) ?: return null
                        val b = numeric(v.right, depth - 1) ?: return null
                        when (v.operation) {
                            "/" -> a or b or ALWAYS_FLOAT
                            "+", "-", "*" -> a or b
                            else -> return null
                        }
                    }
                    else -> return null
                }
                types[v] = fact
                return fact
            }
            for (index in 0 until body.lastIndex) {
                val declaration = body[index] as? Statement.Declare ?: return null
                val symbol = declaration.symbols.singleOrNull() ?: return null
                val initializer = declaration.initializers.singleOrNull() ?: return null
                if (symbol in symbols) return null
                symbols[symbol] = numeric(initializer, 5) ?: return null
            }
            val output = numeric(result, 5) ?: return null
            if (output and (ALWAYS_FLOAT - 1) == 0 || operations == 0) return null
            return Proof(if (output and ALWAYS_FLOAT != 0) FLOATING else NUMERIC, types)
        }
    }
}
