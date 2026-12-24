package demo;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;
import com.nekolaska.ui.ViewFrame;

public final class MeterView extends View {
    private final ViewFrame callback;

    public MeterView(Context context, ViewFrame.Painter callback) {
        super(context);
        this.callback = new ViewFrame(callback);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (callback != null) callback.draw(this, canvas);
    }
}
