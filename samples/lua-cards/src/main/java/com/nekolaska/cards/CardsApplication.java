package com.nekolaska.cards;

import android.content.SharedPreferences;
import com.nekolaska.host.PageRows;
import com.nekolaska.ui.LuaApplication;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class CardsApplication extends LuaApplication {
    private List<String[]> cards;

    @Override protected SharedPreferences storage() {
        return getSharedPreferences("study", MODE_PRIVATE);
    }

    @Override protected Object[] request(String key, Object[] args) throws IOException {
        if (cards == null) cards = readDeck();
        SharedPreferences prefs = storage();
        Set<String> previous = prefs.getStringSet("mastered", Collections.emptySet());
        if (key.equals("summary")) {
            int mastered = 0;
            for (String[] card : cards) if (known(card, previous)) mastered++;
            Object saved = prefs.getAll().get("card");
            int current = saved instanceof Number n ? n.intValue() : 1;
            return new Object[]{cards.size(), Math.max(1, Math.min(cards.size(), current)), mastered};
        }
        if (key.equals("deck.page") && args.length == 2) {
            return new Object[]{new PageRows(cards.size(), (Long)args[0], (Long)args[1],
                    new String[]{"title", "question", "learned"}, i -> {
                String[] row = cards.get(i);
                return new Object[]{row[0], row[1], known(row, previous)};
            })};
        }
        if (key.equals("deck.card") && args.length == 1 && args[0] instanceof Long number) {
            int index = number > 0 && number <= cards.size() ? number.intValue() : 1;
            String[] row = cards.get(index - 1);
            return new Object[]{index, cards.size(), row[0], row[1], row[2], known(row, previous)};
        }
        return super.request(key, args);
    }

    private boolean known(String[] row, Set<String> previous) {
        return storage().getBoolean("known/" + row[0], previous.contains(row[0]));
    }

    private List<String[]> readDeck() throws IOException {
        List<String[]> rows = new ArrayList<>();
        Set<String> titles = new HashSet<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                getAssets().open("cards.tsv"), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                String[] row = line.split("\\t", -1);
                if (row.length != 3 || row[0].isEmpty() || !titles.add(row[0])) throw new IOException("Invalid card");
                rows.add(row);
            }
        }
        if (rows.isEmpty()) throw new IOException("Empty deck");
        return rows;
    }
}
