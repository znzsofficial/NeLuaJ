package cards;

import android.view.View;
import android.widget.Button;

final class Card {
    private final String question;
    private final String answer;
    private boolean revealed;

    Card(Button button, String question, String answer) {
        this.question = question;
        this.answer = answer;
        button.setText(question);
    }

    void flip(View view) {
        revealed = !revealed;
        ((Button) view).setText(revealed ? answer : question);
    }
}
