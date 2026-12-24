// java-only: Java 方法反射绑定
package org.luajvm.bind;

import com.nekolaska.rules.JavaSetterRules;
import com.nekolaska.runtime.PageJavaContext;
import org.luajvm.core.LuaErrors;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaThread;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaCall;
import org.luajvm.vm.LuaVM;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * 包装 Java 方法的 LuaValue。
 *
 * <p>Java 特有：C 无对应。参数转换/打分/错误协议见基类 {@link ExecutableBinding}。
 */
class JavaMethod extends ExecutableBinding {

    final Method method;
    private final Class<?> returnType;
    final boolean listenerSetter;

    private JavaMethod(Method m) {
        super(m);
        this.method = m;
        this.returnType = m.getReturnType();
        this.listenerSetter = JavaSetterRules.listenerCandidate(m.getName(), params.fixedargs.length,
                params.varargs != null, java.lang.reflect.Modifier.isStatic(m.getModifiers()), returnType == void.class) &&
                parameter(0).isInterface();
    }

    /**
     * java-only：按 ClassLoader 可回收性分层的缓存（语义与理由见
     * {@link ExecutableBinding#EXECUTABLES}）。自定义 loader 的类改由
     * {@code JavaClass.methodMap}（实例字段，按 {@code Globals} 缓存）承载 ⇒
     * 每类每状态仍仅构造一次，丢弃 {@code Globals} 即全部释放。
     */
    static JavaMethod forMethod(Method m) {
        boolean cache = BindCaches.cacheable(m.getDeclaringClass());
        if (cache) {
            JavaMethod hit = (JavaMethod) EXECUTABLES.get(m);
            if (hit != null) return hit;
        }
        JavaMethod j;
        try {
            j = new JavaMethod(m);
        } catch (NoClassDefFoundError ignored) {
            return null;   // 签名引用了缺失的类；调用点会跳过
        }
        if (cache) EXECUTABLES.put(m, j);
        return j;
    }

    /** 判据与实现见 {@link BindCaches#cacheable}（三处共享的公共设施）。 */
    static boolean cacheable(Class<?> c) {
        return BindCaches.cacheable(c);
    }

    static LuaFunction forMethods(JavaMethod[] m) {
        return new Overload(m);
    }

    @Override
    public Varargs call(Varargs args) {
        // 1-arg (instance only, no method args) -> 避开 subargs(2) 分配。
        //   subargs(2) 对 narg()>1 会 new LuaValue[]，NONE 是单例常量零分配。
        //   Android ART 无标量替换，收益大于 JVM。
        if (args.narg() == 1) return invokeJavaMethod(args.arg1(), LuaValue.NONE);
        return invokeJavaMethod(args.arg1(), args.subargs(2));
    }

    public Varargs invokeJavaMethod(LuaValue obj, Varargs args) {
        if (params.varargs == null && params.fixedargs.length != args.narg())
            throw new IllegalArgumentException(method.toString());
        Object instance = obj.checkuserdata();
        // convertArgs 的数组**不含** receiver（Method.invoke 单独收 instance），
        //   0 参方法复用 EMPTY_ARGS 常量。
        Object[] a = MemberSupport.convertArgs(params, args);
        return invokePrepared(obj, instance, a, listenerSetter ? args.arg1() : null);
    }

    // Snapshot Lua arguments before coercion. A callback may re-enter this same binding,
    // so only the empty reflection argument array can be shared across calls.
    private LuaValue invokeSmall(JavaObject obj, LuaValue first, LuaValue second, LuaValue third) {
        Object instance = obj.checkuserdata();
        var p = params.fixedargs;
        Object[] values = switch (p.length) {
            case 0 -> MemberSupport.EMPTY_ARGS;
            case 1 -> new Object[]{p[0].coerce(first)};
            case 2 -> new Object[]{p[0].coerce(first), p[1].coerce(second)};
            case 3 -> new Object[]{p[0].coerce(first), p[1].coerce(second), p[2].coerce(third)};
            default -> throw new AssertionError();
        };
        return invokePrepared(obj, instance, values, first);
    }

    private LuaValue invokePrepared(LuaValue obj, Object instance, Object[] a, LuaValue first) {
        try {
            if (returnType == Void.TYPE) {
                PageJavaContext page = listenerSetter ? PageJavaContext.executing() : null;
                if (page == null) InvokeSupport.invokeVoid(method, instance, a);
                else {
                    boolean automatic = first.isfunction() || first.istable();
                    var change = page.listenerChange(instance, method, a[0], automatic);
                    try {
                        InvokeSupport.invokeVoid(method, instance, a);
                    } catch (Throwable failed) {
                        if (change != null) change.finish(false);
                        throw failed;
                    }
                    if (change != null) change.finish(true);
                }
                return obj;
            }
            return Coercion.toLua(InvokeSupport.invoke(method, instance, a));
        } catch (InvocationTargetException e) {
            LuaErrors.error(method + " " + e.getTargetException(), e.getTargetException());
        } catch (Throwable e) {
            return LuaErrors.error("coercion error " + method + " " + e);
        }
        return LuaValue.NIL;
    }

    /** 静态方法路径（无 receiver）：子类不使用 invokeConverted 协议，桩实现上抛。 */
    @Override
    Varargs invoke(Object[] a) throws Throwable {
        throw new UnsupportedOperationException("method invoke goes through invokeJavaMethod");
    }

    @Override
    public String toJavaString() {
        return "JavaMethod{\n  " + method + "\n}";
    }

    static class Overload extends LuaFunction implements JavaBinding {
        final JavaMethod[] methods;
        private final JavaMethod[] listeners;

        Overload(JavaMethod[] methods) {
            this.methods = methods;
            int count = 0;
            for (JavaMethod method : methods) if (method.listenerSetter) count++;
            if (count == 0) listeners = null;
            else if (count == methods.length) listeners = methods;
            else {
                listeners = new JavaMethod[count];
                int i = 0;
                for (JavaMethod method : methods) if (method.listenerSetter) listeners[i++] = method;
            }
        }

        // Only event shorthand narrows the group. In particular, nil must not tie with a String overload.
        JavaMethod selectListener(LuaValue value) {
            if (listeners == null) return null;
            return listeners.length == 1 ? listeners[0] : ExecutableBinding.select(listeners, value);
        }

        @Override
        public Varargs call(Varargs args) {
            Varargs values = args.narg() == 2 ? args.arg(2) : args.subargs(2);
            return invokeBound(args.arg1(), values);
        }

        Varargs invokeBound(LuaValue receiver, Varargs values) {
            JavaMethod best = ExecutableBinding.select(methods, values);
            if (best == null) LuaErrors.error("no coercible public method\n" + this);
            return best.invokeJavaMethod(receiver, values);
        }

        @Override
        public String toJavaString() {
            StringBuilder buf = new StringBuilder("JavaMethod{\n");
            for (JavaMethod m : methods) buf.append("  ").append(m.method).append("\n");
            return buf.append("}").toString();
        }
    }

    /**
     * 绑定实例的方法包装，用于 OOP 风格调用。
     */
    public static class JavaOOMethod extends LuaFunction implements JavaBinding, LuaCall.MethodTarget {
        private final JavaObject mObj;
        private final LuaValue mMethod;
        private final int smallArity;
        private final int self;
        private volatile JavaOOMethod colon;
        private volatile CompiledJavaCall compiledCall;

        CompiledJavaCall compiledCall() {
            if (getClass() != JavaOOMethod.class || !CompiledJavaCall.supports(mObj))
                return null;
            CompiledJavaCall site = compiledCall;
            if (site == null) compiledCall = site = CompiledJavaCall.resolve(mObj, mMethod, self);
            return site;
        }

        public JavaOOMethod(JavaObject obj, LuaValue m) {
            this(obj, m, 0);
        }

        private JavaOOMethod(JavaObject obj, LuaValue m, int self) {
            mObj = obj;
            mMethod = m;
            this.self = self;
            smallArity = m instanceof JavaMethod jm && jm.params.varargs == null &&
                    jm.params.fixedargs.length <= 3 ? jm.params.fixedargs.length : -1;
        }

        // Never mutate a cached method's call mode: argument evaluation can re-enter
        // the same method or suspend. A method stored on a different Lua table must
        // still receive that table as an ordinary argument.
        @Override public LuaValue forReceiver(LuaValue receiver) {
            if (receiver != mObj || self != 0) return this;
            JavaOOMethod target = colon;
            if (target == null) colon = target = new JavaOOMethod(mObj, mMethod, 1);
            return target;
        }

        @Override
        public int callOnStack(LuaThread thread, int func, int narg) {
            if (!LIB_CALLONSTACK) return -1;
            LuaValue[] stack = thread.stack;
            int count = narg - self;
            if (count < 0) return -1;
            if (mMethod instanceof Overload overload) {
                if (count > 1) return -1;
                Varargs values = count == 0 ? LuaValue.NONE : stack[func + 1 + self];
                return push(thread, overload.invokeBound(mObj, values));
            }
            if (smallArity != count) return -1;
            int i = func + 1 + self;
            LuaValue result = ((JavaMethod) mMethod).invokeSmall(mObj,
                    smallArity > 0 ? stack[i] : null,
                    smallArity > 1 ? stack[i + 1] : null,
                    smallArity > 2 ? stack[i + 2] : null);
            return push(thread, result);
        }

        private static int push(LuaThread thread, Varargs result) {
            if (result.narg() == 0) return 0;
            // Conversion or Java calls can grow the stack. Publish to the current frame.
            LuaVM.checkStack(thread, 1);
            thread.stack[thread.top++] = result.arg1();
            return 1;
        }

        @Override
        public Varargs call(Varargs args) {
            int count = args.narg() - self;
            if (count < 0) return LuaErrors.error("Missing method receiver");
            if (smallArity == count) {
                int i = 1 + self;
                return ((JavaMethod) mMethod).invokeSmall(mObj,
                        smallArity > 0 ? args.arg(i) : null,
                        smallArity > 1 ? args.arg(i + 1) : null,
                        smallArity > 2 ? args.arg(i + 2) : null);
            }
            if (self != 0) args = count == 1 ? args.arg(2) : args.subargs(2);
            if (mMethod instanceof JavaMethod jm) return jm.invokeJavaMethod(mObj, args);
            if (mMethod instanceof Overload overload) return overload.invokeBound(mObj, args);
            return ((LuaFunction) mMethod).call(Varargs.of(mObj, args));
        }

        @Override
        public int type() {
            return mMethod.type();
        }

        @Override
        public String typeName() {
            return mMethod.typeName();
        }

        @Override
        public String toJavaString() {
            return mMethod.toJavaString();
        }
    }
}
