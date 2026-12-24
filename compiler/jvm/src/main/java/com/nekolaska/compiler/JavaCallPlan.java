package com.nekolaska.compiler;

import com.nekolaska.compiler.JavaCallSignatures.Target;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Optional per-unit hints for guarded Java calls. No reflection or class loading.
 * Even a syntactic java.new can be replaced at runtime: the emitted site must
 * still validate the actual bound method, exact receiver class and conversions.
 */
final class JavaCallPlan {
    record Hint(String owner, String name, String descriptor) {}
    private final Map<Value.Invocation, Hint> hints = new IdentityHashMap<>();

    static JavaCallPlan analyze(CompilerInput.Locals input) {
        var plan = new JavaCallPlan();
        new Scan(input.getMetadata(), plan).block(input.getBody(), 0);
        return plan;
    }

    Hint resolve(Value.Invocation site) { return hints.get(site); }

    /** Select the runtime adapter, never a receiver. Even a known site must guard the
     * method obtained before evaluating the arguments. List operations also have a
     * generic adapter when the signature is unknown or the final argument is open. */
    enum Dispatch { LUA, COLLECTION, GUARDED }

    Dispatch dispatch(Value.Invocation site) {
        String name;
        if (site instanceof Value.Apply call && call.getCallee() instanceof Value.MemberRead field)
            name = field.getName();
        else if (site instanceof Value.Method method) name = method.getName();
        else if (site instanceof Value.SafeCall safe) name = safe.getName();
        else return Dispatch.LUA;
        Hint hint = resolve(site);
        if (hint != null && hint.name().equals(name)) return Dispatch.GUARDED;
        return switch (name) {
            case "size", "get", "add" -> Dispatch.COLLECTION;
            default -> Dispatch.LUA;
        };
    }

    private static final class Scan {
        private final ProgramMetadata metadata;
        private final JavaCallPlan plan;
        // Symbols are unique lexical declaration offsets. Whole-unit writes,
        // including nested closures, invalidate a binding before the scan starts.
        private final Map<Integer, Target> types = new HashMap<>();
        private int remaining = 16384;

        Scan(ProgramMetadata metadata, JavaCallPlan plan) {
            this.metadata = metadata;
            this.plan = plan;
        }

        private void block(List<Statement> body, int depth) {
            for (Statement stmt : body) {
                if (--remaining < 0 || depth >= 128) return;
                int next = depth + 1;
                if (stmt instanceof Statement.Declare s) {
                    for (int i = 0; i < s.getInitializers().size(); i++) {
                        if (remaining <= 0) return;
                        Target type = visit(s.getInitializers().get(i), next);
                        if (type != null && i < s.getSymbols().size() && types.size() < 512) {
                            int symbol = s.getSymbols().get(i);
                            if (!metadata.isRebound(symbol)) types.put(symbol, type);
                        }
                    }
                } else if (stmt instanceof Statement.LocalFunction s) block(s.getBody(), next);
                else if (stmt instanceof Statement.Exit s) values(s.getValues(), next);
                else if (stmt instanceof Statement.Effect s) visit(s.getCall(), next);
                else if (stmt instanceof Statement.Store s) visit(s.getValue(), next);
                else if (stmt instanceof Statement.AssignList s) values(s.getValues(), next);
                else if (stmt instanceof Statement.Compound s) visit(s.getRhs(), next);
                else if (stmt instanceof Statement.Destructure s) visit(s.getSource(), next);
                else if (stmt instanceof Statement.Scope s) block(s.getBody(), next);
                else if (stmt instanceof Statement.For s) {
                    values(s.getInputs(), next);
                    block(s.getBody(), next);
                } else if (stmt instanceof Statement.While s) {
                    visit(s.getTest(), next);
                    block(s.getBody(), next);
                } else if (stmt instanceof Statement.Repeat s) {
                    block(s.getBody(), next);
                    visit(s.getTest(), next);
                } else if (stmt instanceof Statement.Choose s) for (var arm : s.getArms()) {
                    if (--remaining < 0) return;
                    visit(arm.getTest(), next);
                    block(arm.getBody(), next);
                }
            }
        }

        private Target values(List<Value> values, int depth) {
            Target first = null;
            int index = 0;
            for (Value v : values) {
                if (remaining <= 0) return null;
                var type = visit(v, depth);
                if (index++ == 0) first = type;
            }
            return first;
        }

        private Target visit(Value v, int depth) {
            if (v == null || --remaining < 0 || depth >= 128) return null;
            int next = depth + 1;
            if (v instanceof Value.Read read) return types.get(read.getSymbol());
            if (v instanceof Value.Constant literal && literal.getKind() == ValueKind.STRING) return Target.TEXT;
            if (v instanceof Value.Apply call) {
                var args = call.getArguments();
                var first = values(args, next);
                if (call.getCallee() instanceof Value.MemberRead member) {
                    var base = member.getReceiver();
                    var type = visit(base, next);
                    if (base instanceof Value.Host host && host.getName().equals("java"))
                        return factory(member.getName(), args, first);
                    if (type != null && type.boundClass() && member.getName().equals("new"))
                        return type.construct("()", args.size());
                    return addHint(call, type, member.getName(), args, first);
                }
                var type = visit(call.getCallee(), next);
                return type == null ? null : type.construct("()", args.size());
            } else if (v instanceof Value.Method call) {
                var first = values(call.getArguments(), next);
                return addHint(call, visit(call.getReceiver(), next), call.getName(), call.getArguments(), first);
            } else if (v instanceof Value.SafeCall call) {
                var first = values(call.getArguments(), next);
                // A safe call may return nil without invoking the method.
                addHint(call, visit(call.getReceiver(), next), call.getName(), call.getArguments(), first);
            } else if (v instanceof Value.Lambda fn) block(fn.getBody(), next);
            else if (v instanceof Value.Binary b) { visit(b.getLeft(), next); visit(b.getRight(), next); }
            else if (v instanceof Value.Coalesce b) { visit(b.getLeft(), next); visit(b.getRight(), next); }
            else if (v instanceof Value.MemberRead r) visit(r.getReceiver(), next);
            else if (v instanceof Value.SafeRead r) visit(r.getReceiver(), next);
            else if (v instanceof Value.IndexRead r) { visit(r.getReceiver(), next); visit(r.getKey(), next); }
            else if (v instanceof Value.Not n) visit(n.getOperand(), next);
            else if (v instanceof Value.Negate n) visit(n.getOperand(), next);
            else if (v instanceof Value.BitNot n) visit(n.getOperand(), next);
            else if (v instanceof Value.Length n) visit(n.getOperand(), next);
            else if (v instanceof Value.Interpolate s) {
                values(s.getHoles(), next);
                return Target.TEXT;
            }
            else if (v instanceof Value.Branch b) {
                visit(b.getTest(), next); visit(b.getYes(), next); visit(b.getNo(), next);
            } else if (v instanceof Value.TableValue table) for (var field : table.getEntries()) {
                if (remaining <= 0) return null;
                visit(field.getKey(), next);
                visit(field.getValue(), next);
            }
            return null;
        }

        private static String literal(Value v) {
            if (!(v instanceof Value.Constant c) || c.getKind() != ValueKind.STRING) return null;
            String s = c.getSpelling();
            if (s.length() < 2 || s.length() > 128) return null;
            char quote = s.charAt(0);
            if ((quote != '\'' && quote != '"') || s.charAt(s.length() - 1) != quote) return null;
            return s.substring(1, s.length() - 1);
        }

        private static boolean open(List<Value> args) {
            return !args.isEmpty() && args.get(args.size() - 1) instanceof Value.Multiple tail
                    && tail.getResults() == Results.OPEN;
        }

        private static Target factory(String method, List<Value> args, Target first) {
            if (args.isEmpty() || open(args)) return null;
            var named = Target.bind(literal(args.get(0)));
            if (method.equals("bind") && args.size() == 1) return named;
            if (!method.equals("new") || args.size() < 2) return null;
            var type = named != null ? named : first;
            return type == null ? null : type.construct(literal(args.get(1)), args.size() - 2);
        }

        private Target addHint(Value.Invocation site, Target receiver, String name, List<Value> args, Target first) {
            if (plan.hints.size() >= 128 || open(args)) return null;
            var candidate = JavaCallSignatures.resolve(receiver, name, args.size(), first);
            if (candidate == null) return null;
            plan.hints.put(site, candidate.hint());
            return candidate.result();
        }
    }
}
