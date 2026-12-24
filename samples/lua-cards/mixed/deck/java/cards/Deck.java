package cards;

import android.content.res.Resources;
import android.graphics.drawable.ColorDrawable;
import android.widget.Button;
import android.widget.TextView;
import de.hdodenhof.circleimageview.CircleImageView;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.example.luaflip.R;

public final class Deck {
    private final List<CSVRecord> rows;
    private int position;

    private Deck(Resources resources) throws IOException {
        try (InputStreamReader text = new InputStreamReader(resources.openRawResource(R.raw.cards), "UTF-8");
             CSVParser parser = CSVFormat.TDF.parse(text)) {
            rows = new ArrayList<>(parser.getRecords());
        }
        if (rows.isEmpty()) throw new IOException("题库为空");
        for (CSVRecord row : rows) {
            if (row.size() != 3) throw new IOException("每行需要主题、题目和答案");
        }
    }

    public static void bind(Button card, Button advance, TextView topic, CircleImageView progress) throws IOException {
        Deck deck = new Deck(card.getContext().getResources());
        deck.show(card, topic, progress);
        advance.setOnClickListener(view -> {
            Collections.rotate(deck.rows, -1);
            deck.position = (deck.position + 1) % deck.rows.size();
            deck.show(card, topic, progress);
        });
    }

    private void show(Button card, TextView topic, CircleImageView progress) {
        CSVRecord row = rows.get(0);
        topic.setText((position + 1) + " / " + rows.size() + " · " + row.get(0));
        progress.setImageDrawable(new ColorDrawable(position == rows.size() - 1 ? 0xff21805b : 0xff5369bd));
        progress.setContentDescription(position == rows.size() - 1 ? "本轮最后一题" : "学习中");
        Flip.bind(card, row.get(1), row.get(2));
    }
}
