package cards;

import android.view.View;
import android.widget.Button;

public final class Flip {
    public static void bind(Button button, String question, String answer) {
        Card card = new Card(button, question, answer);
        button.setOnClickListener(new View.OnClickListener() {
            public void onClick(View view) {
                card.flip(view);
            }
        });
    }
}
