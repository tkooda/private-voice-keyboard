package com.ionecho.privatevoicekeyboard;

import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Collections;
import java.util.List;

/** Edits the "replace X with Y" rules, kept sorted by X. */
public class ReplaceRulesActivity extends AppCompatActivity {

    private List<TextRules.Rule> rules;
    private LinearLayout list;
    private View listCard;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_replace_rules);
        setSupportActionBar(findViewById(R.id.toolbar));
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        // Default ON: the marker file is the opt-out.
        CompoundButton enable = findViewById(R.id.switch_replace_rules);
        enable.setChecked(!ModelStore.hasMarker(this, TextRules.REPLACE_OFF));
        enable.setOnCheckedChangeListener((button, on) ->
                ModelStore.setMarker(this, TextRules.REPLACE_OFF, !on));
        list = findViewById(R.id.rule_list);
        listCard = findViewById(R.id.rule_card);
        rules = TextRules.loadRules(getFilesDir());
        findViewById(R.id.btn_add_rule).setOnClickListener(v -> showEditDialog(-1));
        showRules();
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    private void showRules() {
        Collections.sort(rules, (a, b) -> a.from.compareToIgnoreCase(b.from));
        list.removeAllViews();
        for (int i = 0; i < rules.size(); i++) {
            TextRules.Rule r = rules.get(i);
            View row = getLayoutInflater().inflate(R.layout.item_replace_rule, list, false);
            ((TextView) row.findViewById(R.id.txt_rule_from)).setText(r.from);
            ((TextView) row.findViewById(R.id.txt_rule_to)).setText(
                    r.to.isEmpty() ? getString(R.string.replace_rule_delete_word) : r.to);
            ((TextView) row.findViewById(R.id.txt_rule_mode)).setText(
                    r.always ? R.string.replace_rule_mode_always : R.string.replace_rule_mode_smart);
            if (i == 0) row.findViewById(R.id.rule_divider).setVisibility(View.GONE);
            int index = i;
            row.setOnClickListener(v -> showEditDialog(index));
            list.addView(row);
        }
        listCard.setVisibility(rules.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** Edits rule {@code index}, or adds a new one if it is -1. */
    private void showEditDialog(int index) {
        View view = getLayoutInflater().inflate(R.layout.dialog_replace_rule, null);
        EditText from = view.findViewById(R.id.edit_rule_from);
        EditText to = view.findViewById(R.id.edit_rule_to);
        MaterialButtonToggleGroup mode = view.findViewById(R.id.toggle_rule_mode);
        // A new rule starts as "Always".
        boolean always = index < 0 || rules.get(index).always;
        mode.check(always ? R.id.btn_rule_always : R.id.btn_rule_smart);
        if (index >= 0) {
            from.setText(rules.get(index).from);
            to.setText(rules.get(index).to);
        } else {
            followTypedText(to, mode);
        }
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(index >= 0 ? R.string.replace_rule_edit_title : R.string.replace_rules_add)
                .setView(view)
                .setPositiveButton(R.string.replace_rule_save, (d, w) -> {
                    String x = from.getText().toString().trim();
                    if (x.isEmpty()) return;
                    if (index >= 0) rules.remove(index);
                    // One rule per X.
                    for (int i = rules.size() - 1; i >= 0; i--) {
                        if (rules.get(i).from.equalsIgnoreCase(x)) rules.remove(i);
                    }
                    rules.add(new TextRules.Rule(x, to.getText().toString(),
                            mode.getCheckedButtonId() == R.id.btn_rule_always));
                    save();
                })
                .setNegativeButton(android.R.string.cancel, null);
        if (index >= 0) {
            builder.setNeutralButton(R.string.replace_rule_remove, (d, w) -> {
                rules.remove(index);
                save();
            });
        }
        AlertDialog dialog = builder.show();
        // Only the dialog of an existing rule has a Delete button; it is red.
        Button delete = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (delete != null) {
            delete.setTextColor(MaterialColors.getColor(this,
                    com.google.android.material.R.attr.colorError, Color.RED));
        }
        from.requestFocus();
    }

    /**
     * Until the user taps the mode toggle, the mode of a new rule follows its
     * typed text: "Smart match" for punctuation only, else "Always".
     */
    private static void followTypedText(EditText to, MaterialButtonToggleGroup mode) {
        boolean[] picked = {false};
        View.OnClickListener pick = v -> picked[0] = true;
        mode.findViewById(R.id.btn_rule_smart).setOnClickListener(pick);
        mode.findViewById(R.id.btn_rule_always).setOnClickListener(pick);
        to.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                if (picked[0]) return;
                mode.check(TextRules.startsAlways(s.toString())
                        ? R.id.btn_rule_always : R.id.btn_rule_smart);
            }
        });
    }

    private void save() {
        TextRules.saveRules(getFilesDir(), rules);
        showRules();
    }
}
