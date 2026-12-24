package cards;

import android.widget.Button;

public final class Flip {
    public static void bind(Button button, String question, String answer) {
        Card card = new Card(button, question, answer);
        button.setOnClickListener(view -> card.flip(view));
    }
}
