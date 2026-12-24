package android.widget;

/** JVM-only layout fixture. Matching the binary name exercises the real widget registry. */
public class Button {
    public interface Click { void onClick(Button view); }
    public final String context;
    public float alpha;
    public Click click;
    public Button(String context) { this.context = context; }
    public void setAlpha(float alpha) { this.alpha = alpha; }
    public void setOnClickListener(Click click) { this.click = click; }
}
