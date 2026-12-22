package dev.notune.transcribe;

import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

/** Picks the extra keys shown beside the record button in the keyboard. */
public class ExtraKeysActivity extends AppCompatActivity {

    private static final String[] SYMBOLS = {
            ".", ",", "?", "!", ":", ";", "'", "\"", "-", "(", ")", "...", "/", "@", "&", "*", "#"};
    private static final String[] ACTIONS = {
            ExtraKeys.SPACE, ExtraKeys.NEWLINE, ExtraKeys.DELETE_WORD, ExtraKeys.BACKSPACE};

    private String[] keys;
    private LinearLayout list;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_extra_keys);
        setSupportActionBar(findViewById(R.id.toolbar));
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        list = findViewById(R.id.key_list);
        keys = ExtraKeys.load(getFilesDir());
        showKeys();
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    private void showKeys() {
        list.removeAllViews();
        TypedValue bg = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, bg, true);
        int pad = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 12, getResources().getDisplayMetrics()));
        for (int i = 0; i < ExtraKeys.SLOTS; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, pad, 0, pad);
            row.setBackgroundResource(bg.resourceId);
            TextView title = new TextView(this);
            title.setText(slotName(i));
            title.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge);
            TextView value = new TextView(this);
            value.setText(label(keys[i]));
            value.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
            row.addView(title);
            row.addView(value);
            int slot = i;
            row.setOnClickListener(v -> showPicker(slot));
            list.addView(row);
        }
    }

    private String slotName(int slot) {
        return slot < 3 ? getString(R.string.extra_key_left, slot + 1)
                : getString(R.string.extra_key_right, slot - 2);
    }

    private String label(String key) {
        switch (key) {
            case ExtraKeys.NONE: return getString(R.string.extra_key_none);
            case ExtraKeys.SPACE: return getString(R.string.ime_space);
            case ExtraKeys.NEWLINE: return getString(R.string.extra_key_newline);
            case ExtraKeys.DELETE_WORD: return getString(R.string.extra_key_delete_word);
            case ExtraKeys.BACKSPACE: return getString(R.string.ime_backspace);
            default: return ExtraKeys.textOf(key);
        }
    }

    private void showPicker(int slot) {
        int count = 1 + SYMBOLS.length + ACTIONS.length + 1;
        String[] values = new String[count];
        String[] labels = new String[count];
        int n = 0;
        values[n++] = ExtraKeys.NONE;
        for (String s : SYMBOLS) values[n++] = ExtraKeys.text(s);
        for (String a : ACTIONS) values[n++] = a;
        for (int i = 0; i < n; i++) labels[i] = label(values[i]);
        labels[n] = getString(R.string.extra_key_custom);
        new MaterialAlertDialogBuilder(this)
                .setTitle(slotName(slot))
                .setItems(labels, (d, which) -> {
                    if (which < values.length - 1) {
                        setKey(slot, values[which]);
                    } else {
                        showCustomDialog(slot);
                    }
                })
                .show();
    }

    private void showCustomDialog(int slot) {
        TextInputLayout layout = new TextInputLayout(this);
        int pad = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 24, getResources().getDisplayMetrics()));
        layout.setPadding(pad, pad / 3, pad, 0);
        layout.setHint(getString(R.string.extra_key_custom_hint));
        TextInputEditText edit = new TextInputEditText(layout.getContext());
        edit.setInputType(InputType.TYPE_CLASS_TEXT);
        edit.setMaxLines(1);
        if (ExtraKeys.isText(keys[slot])) edit.setText(ExtraKeys.textOf(keys[slot]));
        layout.addView(edit);
        new MaterialAlertDialogBuilder(this)
                .setTitle(slotName(slot))
                .setView(layout)
                .setPositiveButton(R.string.replace_rule_save, (d, w) -> {
                    String text = edit.getText() == null ? "" : edit.getText().toString();
                    setKey(slot, text.isEmpty() ? ExtraKeys.NONE : ExtraKeys.text(text));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        edit.requestFocus();
    }

    private void setKey(int slot, String key) {
        keys[slot] = key;
        ExtraKeys.save(getFilesDir(), keys);
        showKeys();
    }
}
