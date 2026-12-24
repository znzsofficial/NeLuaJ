package com.nekolaska.compiler;

import com.nekolaska.language.NeLuaSource;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** Positive list for automatic selection. Explicit Class builds retain the wider emitter subset. */
public final class AutoClassPolicy {
    // Owner calls run without VM instruction hooks. Bound every path together,
    // including unused branches, tuple construction and parameter/local slots.
    private static final int OWNER_NODES = 64;
    private static final int OWNER_WIDTH = 4;
    private static final int OWNER_STRING_BYTES = 64;
    private final String source;
    private final boolean owner;
    private int remaining = OWNER_NODES;
    private int functions;
    private List<Integer> parameters;
    private Integer variadic;

    private AutoClassPolicy(String source, boolean owner) {
        this.source = source;
        this.owner = owner;
    }

    /** Null selects Class. Once selected, emission and toolchain failures are build errors. */
    public static String rejection(CompilerInput.Locals input) {
        return check(input, false);
    }

    /** Bound the complete exported data tree and every leaf function on the page owner. */
    public static String ownerRejection(CompilerInput.Locals input) {
        return check(input, true);
    }

    private static String check(CompilerInput.Locals input, boolean owner) {
        var policy = new AutoClassPolicy(input.getSource(), owner);
        var metadata = input.getMetadata();
        if (!metadata.getSuspensions().isEmpty())
            return policy.at(metadata.getSuspensions().get(0).getSpan(), "含有挂起点");
        // PhoneBundle verifies the complete synchronous dependency set before emission.
        if (owner && !metadata.getImports().isEmpty()) return "主线程模块不允许加载依赖";
        if (policy.source.length() >= ClassCapabilities.MAX_LINE
                && NeLuaSource.line(policy.source, policy.source.length()) > ClassCapabilities.MAX_LINE)
            return "超出 Class 行号范围";
        policy.variadic = owner ? null : Value.Varargs.CHUNK;
        return policy.module(input.getBody());
    }

    private String at(Span span, String reason) {
        return "第 " + NeLuaSource.line(source, span.getStart()) + " 行：" + reason;
    }

    private String module(List<Statement> body) {
        // The Class emitter compiles the whole chunk, so every exported shape it
        // supports is eligible: functions, tables, constants and top-level logic.
        return owner ? ownerModule(body) : block(body);
    }

    private String ownerModule(List<Statement> body) {
        if (!body.isEmpty() && body.get(body.size() - 1) instanceof Statement.Exit exit
                && exit.getValues().size() == 1) {
            Value exported = exit.getValues().get(0);
            if (body.size() == 1 && exported instanceof Value.TableValue table)
                return ownerTable(table);
            if (body.size() == 1 && exported instanceof Value.Lambda fn)
                return function(fn.getSpan(), fn.getAsync(), fn.getVariadic(), fn.getCaptures(),
                        fn.getParameters(), fn.getBody());
            if (body.size() == 2 && body.get(0) instanceof Statement.LocalFunction fn
                    && exported instanceof Value.Read read && read.getSymbol() == fn.getSymbol())
                return function(fn.getSpan(), fn.getAsync(), fn.getVariadic(), fn.getCaptures(),
                        fn.getParameters(), fn.getBody());
        }
        return "主线程自动 Class 仅支持直接导出有界表或同步函数";
    }

    // Fresh raw tables only. No aliases, field reads, computed keys, tuple expansion
    // or calls during construction. All nested fields share one module budget.
    private String ownerTable(Value.TableValue table) {
        if (--remaining < 0) return at(table.getSpan(), "超过主线程模块规模上限");
        for (var field : table.getEntries()) {
            Value item = field.getValue();
            if (field.getKey() != null) return at(item.getSpan(), "主线程导出表不支持计算键");
            if (field.getName() != null && field.getName().getBytes(StandardCharsets.UTF_8).length > OWNER_STRING_BYTES)
                return at(item.getSpan(), "主线程字段名过长");
            String reason;
            if (item instanceof Value.TableValue nested) {
                reason = ownerTable(nested);
            } else if (item instanceof Value.Constant) {
                reason = value(item);
            } else if (item instanceof Value.Lambda fn && field.getName() != null) {
                if (--remaining < 0) return at(fn.getSpan(), "超过主线程模块规模上限");
                reason = function(fn.getSpan(), fn.getAsync(), fn.getVariadic(), fn.getCaptures(),
                        fn.getParameters(), fn.getBody());
            } else return at(item.getSpan(), "主线程导出表仅支持静态数据和具名同步函数");
            if (reason != null) return reason;
        }
        return null;
    }

    private String function(Span span, boolean async, Integer varargs, List<Integer> captures,
                            List<Integer> params, List<Statement> body) {
        if (async) return at(span, "异步函数需要 VM");
        if (++functions > ClassCapabilities.MAX_FUNCTIONS) return at(span, "函数数量超过 Class 上限");
        if (owner && varargs != null) return at(span, "可变参数尚未验证");
        if (owner && !captures.isEmpty()) return at(span, "捕获外部变量的函数尚未验证");
        if (owner && params.size() > OWNER_WIDTH) return at(span, "主线程函数参数过多");
        var outerParameters = parameters;
        parameters = params;
        Integer previous = variadic;
        variadic = varargs;
        String reason = block(body);
        variadic = previous;
        parameters = outerParameters;
        return reason;
    }

    private String block(List<Statement> body) {
        for (var stmt : body) {
            if (owner && --remaining < 0) return at(stmt.getSpan(), "超过主线程函数规模上限");
            String reason;
            if (stmt instanceof Statement.Scope scope) {
                if (owner) return at(stmt.getSpan(), "该语句尚未验证 Class 等价性");
                reason = block(scope.getBody());
            } else if (stmt instanceof Statement.LocalFunction fn) {
                if (owner) return at(stmt.getSpan(), "该语句尚未验证 Class 等价性");
                reason = function(fn.getSpan(), fn.getAsync(), fn.getVariadic(), fn.getCaptures(),
                        fn.getParameters(), fn.getBody());
            } else if (stmt instanceof Statement.Declare local) {
                if (owner && local.getSymbols().size() > OWNER_WIDTH)
                    return at(stmt.getSpan(), "主线程单次声明的变量过多");
                reason = tuple(local.getSpan(), local.getInitializers());
            } else if (stmt instanceof Statement.Destructure pattern) {
                reason = owner ? at(stmt.getSpan(), "该语句尚未验证 Class 等价性") : value(pattern.getSource());
            } else if (stmt instanceof Statement.Store update) {
                reason = owner ? at(stmt.getSpan(), "该语句尚未验证 Class 等价性") : value(update.getValue());
            } else if (stmt instanceof Statement.AssignList list) {
                if (owner) return at(stmt.getSpan(), "该语句尚未验证 Class 等价性");
                reason = destinations(list.getTargets());
                if (reason == null) reason = tuple(list.getSpan(), list.getValues());
            } else if (stmt instanceof Statement.Compound compound) {
                if (owner) return at(stmt.getSpan(), "该语句尚未验证 Class 等价性");
                reason = destination(compound.getTarget());
                if (reason == null) reason = operation(compound.getOperation(), compound.getSpan());
                if (reason == null) reason = value(compound.getRhs());
            } else if (stmt instanceof Statement.Exit exit) {
                reason = tuple(exit.getSpan(), exit.getValues());
            } else if (stmt instanceof Statement.Choose choice) {
                reason = null;
                for (var arm : choice.getArms()) {
                    if (arm.getTest() != null && (reason = value(arm.getTest())) != null) break;
                    if ((reason = block(arm.getBody())) != null) break;
                }
            } else if (stmt instanceof Statement.While loop) {
                if (owner) return at(stmt.getSpan(), "该语句尚未验证 Class 等价性");
                reason = value(loop.getTest());
                if (reason == null) reason = block(loop.getBody());
            } else if (stmt instanceof Statement.Repeat loop) {
                if (owner) return at(stmt.getSpan(), "该语句尚未验证 Class 等价性");
                reason = block(loop.getBody());
                if (reason == null) reason = value(loop.getTest());
            } else if (stmt instanceof Statement.For loop) {
                if (owner) return at(stmt.getSpan(), "该语句尚未验证 Class 等价性");
                reason = tuple(stmt.getSpan(), loop.getInputs());
                if (reason == null) reason = block(loop.getBody());
            } else if (stmt instanceof Statement.Jump) {
                reason = owner ? at(stmt.getSpan(), "该语句尚未验证 Class 等价性") : null;
                // Control transfers are resolved by the emitter's FlowGraph.
            } else if (stmt instanceof Statement.Effect call) {
                reason = value(call.getCall());
            } else if (stmt instanceof Statement.Deferred deferred) {
                reason = owner ? at(stmt.getSpan(), "主线程清理需要 VM") : value(deferred.getCleanup());
            } else if (stmt instanceof Statement.Protect protect) {
                if (owner) return at(stmt.getSpan(), "主线程异常清理需要 VM");
                reason = block(protect.getBody());
                if (reason == null && protect.getHandler() != null) reason = block(protect.getHandler());
                if (reason == null && protect.getCleanup() != null) reason = value(protect.getCleanup());
            } else {
                reason = at(stmt.getSpan(), "该语句尚未验证 Class 等价性");
            }
            if (reason != null) return reason;
        }
        return null;
    }

    private String destinations(List<Destination> targets) {
        if (targets.size() > 128) return "赋值目标过多";
        for (var target : targets) {
            String reason = destination(target);
            if (reason != null) return reason;
        }
        return null;
    }

    private String destination(Destination target) {
        if (target instanceof Destination.MemberSlot field) return value(field.getReceiver());
        if (target instanceof Destination.IndexSlot index) {
            String reason = value(index.getReceiver());
            return reason != null ? reason : value(index.getKey());
        }
        return null;
    }

    private String operation(String op, Span span) {
        return ClassCapabilities.operationName(op) == null ? at(span, "该运算尚未验证 Class 等价性") : null;
    }

    private String tuple(Span span, List<Value> values) {
        if (owner && values.size() > OWNER_WIDTH) return at(span, "主线程值列表过长");
        if (values.size() > ClassCapabilities.MAX_TUPLE) return at(span, "值列表超过 Class 上限");
        for (Value item : values) {
            String reason = value(item);
            if (reason != null) return reason;
        }
        return null;
    }

    private String value(Value expr) {
        return value(expr, false);
    }

    private String value(Value expr, boolean againstLiteral) {
        if (owner && --remaining < 0) return at(expr.getSpan(), "超过主线程函数规模上限");
        // Immutable locals can only contain checked scalars. Never let unknown
        // parameters escape, including via a local alias.
        if (owner && expr instanceof Value.Read read && parameters.contains(read.getSymbol()) && !againstLiteral)
            return at(expr.getSpan(), "主线程参数仅可与标量字面量判等");
        if (expr instanceof Value.Read) return null;
        if (expr instanceof Value.Constant literal) {
            // Escapes and newline normalization only shorten the emitted byte string.
            return switch (literal.getKind()) {
                case BOOLEAN, INTEGER, NIL -> null;
                case STRING -> {
                    int bytes = literal.getSpelling().getBytes(StandardCharsets.UTF_8).length;
                    if (owner && bytes > OWNER_STRING_BYTES) yield at(expr.getSpan(), "主线程字符串字面量过长");
                    yield bytes <= ClassCapabilities.MAX_TEXT ? null : at(expr.getSpan(), "字符串超出自动 Class 范围");
                }
                default -> owner ? at(expr.getSpan(), "浮点字面量尚未验证") : null;
            };
        }
        if (expr instanceof Value.Binary binary) {
            String op = binary.getOperation();
            if (owner && !op.equals("and") && !op.equals("or")) {
                // A scalar literal rules out table/userdata pairs (including Java equals).
                // LuaString.raweq checks lengths before comparing any bytes.
                if ((!op.equals("==") && !op.equals("~=")) ||
                        !(binary.getLeft() instanceof Value.Constant || binary.getRight() instanceof Value.Constant))
                    return at(expr.getSpan(), "主线程仅允许与标量字面量判等");
                String reason = value(binary.getLeft(), true);
                return reason != null ? reason : value(binary.getRight(), true);
            }
            if (!op.equals("and") && !op.equals("or") && ClassCapabilities.comparison(op) == null
                    && operation(op, expr.getSpan()) != null) return at(expr.getSpan(), "该运算尚未验证 Class 等价性");
            String reason = value(binary.getLeft());
            return reason != null ? reason : value(binary.getRight());
        }
        if (owner && !(expr instanceof Value.Branch || expr instanceof Value.Match || expr instanceof Value.Coalesce)) {
            // A non-numeric operand can dispatch __unm even when it is a literal.
            if (expr instanceof Value.Negate negate && negate.getOperand().getKind() == ValueKind.INTEGER)
                return value(negate.getOperand());
            if (expr instanceof Value.Not not) return value(not.getOperand());
            if (expr instanceof Value.Invocation) return at(expr.getSpan(), "动态调用的挂起能力未知");
            return at(expr.getSpan(), "该表达式尚未验证 Class 等价性");
        }
        if (expr instanceof Value.Host host)
            return ClassCapabilities.supportsHost(host.getName()) ? null : at(expr.getSpan(), "宿主名称需要 VM");
        if (expr instanceof Value.Module) return null;
        if (expr instanceof Value.Varargs extra) {
            if (variadic == null || extra.getSymbol() != variadic)
                return at(expr.getSpan(), "可变参数绑定不在当前函数");
            return null;
        }
        if (expr instanceof Value.Lambda fn) {
            return function(fn.getSpan(), fn.getAsync(), fn.getVariadic(), fn.getCaptures(),
                    fn.getParameters(), fn.getBody());
        }
        if (expr instanceof Value.Apply call) {
            String reason = value(call.getCallee());
            return reason != null ? reason : tuple(expr.getSpan(), call.getArguments());
        }
        if (expr instanceof Value.Method call) {
            String reason = value(call.getReceiver());
            return reason != null ? reason : tuple(expr.getSpan(), call.getArguments());
        }
        if (expr instanceof Value.SafeCall call) {
            String reason = value(call.getReceiver());
            return reason != null ? reason : tuple(expr.getSpan(), call.getArguments());
        }
        if (expr instanceof Value.MemberRead read) return value(read.getReceiver());
        if (expr instanceof Value.SafeRead read) return value(read.getReceiver());
        if (expr instanceof Value.IndexRead read) {
            String reason = value(read.getReceiver());
            return reason != null ? reason : value(read.getKey());
        }
        if (expr instanceof Value.TableValue table) {
            boolean computed = false, sequential = false;
            for (var field : table.getEntries()) {
                String reason;
                if (field.getName() == null && field.getKey() == null) {
                    sequential = true;
                } else if (field.getKey() != null) {
                    computed = true;
                    if ((reason = value(field.getKey())) != null) return reason;
                }
                // SETLIST can reorder sequential writes relative to explicit numeric keys.
                // Named fields are always explicit writes, independent of source order.
                if (computed && sequential) return at(expr.getSpan(), "计算键和顺序项混合需要 VM");
                if ((reason = value(field.getValue())) != null) return reason;
            }
            return null;
        }
        if (expr instanceof Value.Not not) return value(not.getOperand());
        if (expr instanceof Value.Negate negate) return value(negate.getOperand());
        if (expr instanceof Value.BitNot bitNot) return value(bitNot.getOperand());
        if (expr instanceof Value.Match match) {
            // A raw parameter is safe only against checked literal labels, like ==.
            String reason = value(match.getSelector(), owner);
            if (reason != null) return reason;
            for (var arm : match.getArms()) {
                for (var label : arm.getLabels()) {
                    if (owner && !(label instanceof Value.Constant))
                        return at(label.getSpan(), "主线程 when 仅允许标量字面量分支");
                    if ((reason = value(label)) != null) return reason;
                }
                if ((reason = value(arm.getResult())) != null) return reason;
            }
            return null;
        }
        if (expr instanceof Value.Branch branch) {
            String reason = value(branch.getTest());
            if (reason != null) return reason;
            reason = value(branch.getYes());
            return reason != null ? reason : value(branch.getNo());
        }
        if (expr instanceof Value.Coalesce op) {
            String reason = value(op.getLeft());
            return reason != null ? reason : value(op.getRight());
        }
        if (expr instanceof Value.Length unary) return value(unary.getOperand());
        if (expr instanceof Value.Interpolate
                || expr instanceof Value.Await || expr instanceof Value.Environment)
            return at(expr.getSpan(), "需要 VM 的表达式");
        return at(expr.getSpan(), "该表达式尚未验证 Class 等价性");
    }
}
