package cards;

import android.view.View;
import android.widget.Button;

public final class Flip {
    interface Listener extends View.OnClickListener {
        Card current();

        default void onClick(View view) {
            current().flip(view);
        }
    }

    public static void bind(Button button, String question, String answer) {
        Card card = new Card(button, question, answer);
        button.setOnClickListener(new Listener() {
            public Card current() {
                return card;
            }
        });
    }
}
