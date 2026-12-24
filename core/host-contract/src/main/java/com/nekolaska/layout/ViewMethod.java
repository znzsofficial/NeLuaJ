package com.nekolaska.layout;

/** Public page binding contract, shared by the VM and editor. No Android dependencies. */
public enum ViewMethod {
    getText("", "读取当前文本快照，返回 String"),
    setText("value", "设置文字并更新快照"),
    setError("message", "显示错误，传 nil 或空串清除"),
    requestFocus("", "请求输入焦点"),
    setEnabled("enabled", "启用或禁用控件"),
    setOnClickListener("handler", "绑定无参点击回调，传 nil 解绑");

    public final String signature;
    public final String detail;
    private final int arity;

    ViewMethod(String parameter, String detail) {
        this.signature = name() + "(" + parameter + ")";
        this.detail = detail;
        this.arity = parameter.isEmpty() ? 0 : 1;
    }

    public int arity() { return arity; }

    public boolean allowed(LayoutSpec.Kind kind) {
        return switch (this) {
            case getText, setText, setError -> kind.label();
            case setOnClickListener -> kind != LayoutSpec.Kind.List;
            case requestFocus, setEnabled -> true;
        };
    }
}
