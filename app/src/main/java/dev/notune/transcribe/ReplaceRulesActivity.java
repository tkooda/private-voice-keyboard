package dev.notune.transcribe;

import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Collections;
import java.util.List;

/** Edits the "replace X with Y" rules, kept sorted by X. */
public class ReplaceRulesActivity extends AppCompatActivity {

    private List<TextRules.Rule> rules;
    private LinearLayout list;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_replace_rules);
        // Default ON: the marker file is the opt-out.
        CompoundButton enable = findViewById(R.id.switch_replace_rules);
        enable.setChecked(!ModelStore.hasMarker(this, TextRules.REPLACE_OFF));
        enable.setOnCheckedChangeListener((button, on) ->
                ModelStore.setMarker(this, TextRules.REPLACE_OFF, !on));
        list = findViewById(R.id.rule_list);
        rules = TextRules.loadRules(getFilesDir());
        findViewById(R.id.btn_add_rule).setOnClickListener(v -> showEditDialog(-1));
        showRules();
    }

    private void showRules() {
        Collections.sort(rules, (a, b) -> a.from.compareToIgnoreCase(b.from));
        list.removeAllViews();
        TypedValue bg = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, bg, true);
        int pad = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 12, getResources().getDisplayMetrics()));
        for (int i = 0; i < rules.size(); i++) {
            TextRules.Rule r = rules.get(i);
            TextView row = new TextView(this);
            String text = getString(R.string.replace_rule_row, r.from,
                    r.to.isEmpty() ? getString(R.string.replace_rule_delete_word) : r.to);
            if (r.always) text += "  " + getString(R.string.replace_rule_always_hint);
            row.setText(text);
            row.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge);
            row.setPadding(0, pad, 0, pad);
            row.setBackgroundResource(bg.resourceId);
            int index = i;
            row.setOnClickListener(v -> showEditDialog(index));
            list.addView(row);
        }
    }

    /** Edits rule {@code index}, or adds a new one if it is -1. */
    private void showEditDialog(int index) {
        View view = getLayoutInflater().inflate(R.layout.dialog_replace_rule, null);
        EditText from = view.findViewById(R.id.edit_rule_from);
        EditText to = view.findViewById(R.id.edit_rule_to);
        MaterialButtonToggleGroup mode = view.findViewById(R.id.toggle_rule_mode);
        boolean always = index >= 0 && rules.get(index).always;
        mode.check(always ? R.id.btn_rule_always : R.id.btn_rule_smart);
        if (index >= 0) {
            from.setText(rules.get(index).from);
            to.setText(rules.get(index).to);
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
        builder.show();
        from.requestFocus();
    }

    private void save() {
        TextRules.saveRules(getFilesDir(), rules);
        showRules();
    }
}
