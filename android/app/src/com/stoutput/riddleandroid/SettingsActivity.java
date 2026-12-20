package com.stoutput.riddleandroid;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SettingsActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Config draft;
    private View page;
    private LinearLayout form, rows;
    private EditText reasoning, maxTokens, offset;
    private CheckBox memory, fullscreen;
    private RadioButton fade;
    private TextView result;
    private boolean editing;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        draft = new Config(this);
        page = getLayoutInflater().inflate(R.layout.activity_settings, null);
        setContentView(page);
        toolbar(R.string.settings, R.drawable.ic_add_dark, R.string.oracle_add, v -> edit(null));
        form = findViewById(R.id.settings_content);
        heading(R.string.settings_oracle_heading);
        body(R.string.settings_oracle_help);
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        form.addView(rows);
        renderProfiles();
        body(R.string.oracle_list_help);

        heading(R.string.settings_shared_heading);
        reasoning = field(R.string.settings_reasoning, draft.reasoning, R.string.settings_reasoning_hint);
        maxTokens = field(R.string.settings_max_tokens, draft.maxTokens, 0);
        maxTokens.setInputType(InputType.TYPE_CLASS_NUMBER);
        heading(R.string.settings_memory_heading);
        memory = check(R.string.settings_memory_on, draft.memory);
        body(R.string.settings_memory_help);
        offset = field(R.string.settings_tz, draft.offset, R.string.settings_tz_hint);
        offset.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED
                | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        heading(R.string.settings_display_heading);
        fullscreen = check(R.string.settings_fullscreen, draft.fullscreen);
        body(R.string.settings_fullscreen_help);
        heading(R.string.settings_writing_heading);
        RadioGroup style = new RadioGroup(this);
        radio(style, R.string.settings_style_handwrite, !draft.fade);
        fade = radio(style, R.string.settings_style_fade, draft.fade);
        form.addView(style);
        body(R.string.settings_reply_style_help);

        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(0, dp(16), 0, 0);
        button(actions, R.string.settings_test, R.drawable.button_outline, v -> test(v));
        button(actions, R.string.settings_save, R.drawable.button_primary, v -> save());
        button(actions, R.string.settings_cancel, R.drawable.button_text, v -> finish());
        if (getResources().getConfiguration().screenWidthDp < 336) {
            actions.setOrientation(LinearLayout.VERTICAL);
        }
        form.addView(actions);
        result = new TextView(this);
        result.setTextAppearance(R.style.TextAppearance_Riddle_Body);
        result.setPadding(0, dp(12), 0, 0);
        form.addView(result);
        button(form, R.string.settings_forget, R.drawable.button_text, v ->
                new AlertDialog.Builder(this).setTitle(R.string.settings_forget)
                        .setMessage(R.string.settings_forget_confirm)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok, (d, w) -> {
                            DiaryView.nativeForget();
                            Toast.makeText(this, R.string.settings_forgotten, Toast.LENGTH_SHORT).show();
                        }).show()).setTextColor(getColor(R.color.delete));
    }

    private void toolbar(int title, int icon, int description, View.OnClickListener listener) {
        TextView label = findViewById(R.id.toolbar_title);
        label.setText(title);
        LinearLayout bar = (LinearLayout) label.getParent();
        ImageButton action = (ImageButton) getLayoutInflater().inflate(R.layout.icon_button, bar, false);
        action.setImageResource(icon);
        if (icon == R.drawable.ic_add_dark) action.setImageTintList(getColorStateList(R.color.accent));
        action.setContentDescription(getString(description));
        action.setOnClickListener(listener);
        bar.addView(action);
    }

    private void renderProfiles() {
        rows.removeAllViews();
        if (draft.profiles.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setTextAppearance(R.style.TextAppearance_Riddle_Body);
            empty.setText(R.string.oracle_none);
            empty.setPadding(0, dp(12), 0, dp(12));
            empty.setOnClickListener(v -> edit(null));
            rows.addView(empty);
        }
        for (Config.Oracle o : draft.profiles) {
            View row = getLayoutInflater().inflate(R.layout.oracle_row, rows, false);
            ((TextView) row.findViewById(R.id.oracle_model)).setText(o.model);
            ((TextView) row.findViewById(R.id.oracle_host)).setText(Uri.parse(o.endpoint).getAuthority());
            row.setActivated(o == draft.active);
            row.findViewById(R.id.oracle_check).setActivated(o == draft.active);
            row.findViewById(R.id.oracle_edit).setOnClickListener(v -> edit(o));
            row.setOnClickListener(v -> {
                draft.active = o;
                renderProfiles();
            });
            rows.addView(row);
            View line = new View(this);
            line.setBackgroundColor(getColor(R.color.divider));
            rows.addView(line, -1, 1);
        }
    }

    private void edit(Config.Oracle old) {
        editing = true;
        setContentView(R.layout.activity_oracle_edit);
        toolbar(old == null ? R.string.oracle_new_title : R.string.oracle_edit_title,
                R.drawable.ic_close, android.R.string.cancel, v -> closeEditor());
        EditText endpoint = findViewById(R.id.oracle_endpoint_input);
        EditText key = findViewById(R.id.oracle_key_input);
        EditText model = findViewById(R.id.oracle_model_input);
        ImageButton reveal = findViewById(R.id.oracle_key_reveal);
        TextView help = findViewById(R.id.oracle_key_help);
        View delete = findViewById(R.id.oracle_delete);
        key.setSaveEnabled(false);
        if (old == null) {
            delete.setVisibility(View.GONE);
        } else {
            endpoint.setText(old.endpoint);
            endpoint.setSelection(endpoint.length());
            model.setText(old.model);
            if (!old.key.isEmpty()) {
                key.setHint("•••••••••");
                key.setHintTextColor(getColor(R.color.ink_primary));
                reveal.setVisibility(View.GONE);
                help.setText(R.string.oracle_key_stored);
                help.setVisibility(View.VISIBLE);
                key.setOnFocusChangeListener((v, focused) -> {
                    if (!focused) return;
                    key.setHint(R.string.oracle_key_new_hint);
                    key.setHintTextColor(getColor(R.color.ink_disabled));
                    reveal.setVisibility(View.VISIBLE);
                    help.setText(R.string.oracle_key_replace_help);
                });
            }
            delete.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setMessage(R.string.oracle_delete_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.oracle_delete, (d, w) -> {
                        try {
                            draft.changeProfile(this, old, null, "");
                            setResult(RESULT_OK);
                            closeEditor();
                        } catch (Exception e) {
                            Toast.makeText(this, "Could not delete the oracle.", Toast.LENGTH_LONG).show();
                        }
                    }).show());
        }
        reveal.setOnClickListener(v -> {
            boolean show = key.getTransformationMethod() != null;
            key.setTransformationMethod(show ? null : PasswordTransformationMethod.getInstance());
            key.setSelection(key.length());
            reveal.setImageResource(show ? R.drawable.ic_visibility_off : R.drawable.ic_visibility);
            reveal.setContentDescription(getString(show ? R.string.oracle_key_hide : R.string.oracle_key_show));
        });
        findViewById(R.id.oracle_save).setOnClickListener(v -> {
            String url = value(endpoint);
            Uri uri = Uri.parse(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getHost().isEmpty() || uri.getUserInfo() != null || url.matches(".*\\s.*")) {
                endpoint.setError("Enter an HTTPS endpoint URL.");
                return;
            }
            if (value(model).isEmpty()) {
                model.setError(getString(R.string.oracle_needs_model));
                return;
            }
            String secret;
            try {
                secret = key.length() == 0 ? "" : ApiKey.parse(key.getText().toString());
            } catch (ApiKey.Invalid invalid) {
                key.requestFocus();
                key.setError(invalid.getMessage());
                return;
            }
            if (secret.isEmpty() && (old == null || old.key.isEmpty() || !old.endpoint.equals(url))) {
                key.setError(getString(R.string.oracle_needs_key));
                return;
            }
            try {
                Config.Oracle updated = new Config.Oracle(old == null ? UUID.randomUUID().toString() : old.id,
                        url, old == null ? "" : old.key, value(model));
                draft.changeProfile(this, old, updated, secret);
                setResult(RESULT_OK);
                closeEditor();
            } catch (Exception e) {
                if (e instanceof ApiKey.Invalid) {
                    key.setError(e.getMessage());
                    return;
                }
                Logs.i("Oracle update failed: " + e.getClass().getSimpleName());
                key.setError(secret.isEmpty() ? "Enter the API key again to replace the unreadable key."
                        : "Could not save and verify the key on this device.");
            }
        });
    }

    private void closeEditor() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(
                getWindow().getDecorView().getWindowToken(), 0);
        editing = false;
        setContentView(page);
        renderProfiles();
    }

    @Override public void onBackPressed() {
        if (editing) closeEditor();
        else super.onBackPressed();
    }

    private static String value(EditText field) {
        return field.getText().toString().trim();
    }

    private void collect() {
        draft.reasoning = value(reasoning);
        draft.maxTokens = value(maxTokens);
        draft.offset = value(offset);
        draft.memory = memory.isChecked();
        draft.fullscreen = fullscreen.isChecked();
        draft.fade = fade.isChecked();
    }

    private void save() {
        collect();
        try {
            draft.save(this);
            if (draft.active == null) Toast.makeText(this, R.string.settings_no_key, Toast.LENGTH_LONG).show();
            setResult(RESULT_OK);
            finish();
        } catch (Exception e) {
            result.setText(getString(R.string.settings_write_failed, "Could not store the key."));
        }
    }

    private void test(View button) {
        collect();
        final String settings;
        try {
            settings = draft.engineSettings(this);
        } catch (ApiKey.Invalid invalid) {
            result.setText("Selected oracle: " + invalid.getMessage());
            return;
        } catch (Exception e) {
            result.setText("Could not open the saved key. Replace it in the oracle editor.");
            return;
        }
        button.setEnabled(false);
        result.setText(R.string.settings_testing);
        worker.execute(() -> {
            String reply;
            File blank = null;
            try {
                blank = File.createTempFile("oracle-test", ".png", getCacheDir());
                Bitmap bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.RGB_565);
                bitmap.eraseColor(Color.WHITE);
                try (FileOutputStream out = new FileOutputStream(blank)) {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
                } finally {
                    bitmap.recycle();
                }
                reply = DiaryView.nativeOracleTest(blank.getAbsolutePath(), settings);
            } catch (Exception ex) {
                reply = ex.toString();
            } finally {
                if (blank != null) blank.delete();
            }
            String message = reply == null || reply.isEmpty() ? getString(R.string.settings_test_empty) : reply;
            runOnUiThread(() -> {
                button.setEnabled(true);
                result.setText(message);
            });
        });
    }

    @Override protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    private void text(int id, int appearance, int top, int bottom) {
        TextView label = new TextView(this);
        label.setTextAppearance(appearance);
        label.setText(id);
        label.setPadding(0, dp(top), 0, dp(bottom));
        form.addView(label);
    }

    private void heading(int id) {
        text(id, R.style.TextAppearance_Riddle_Heading, 24, 4);
    }

    private void body(int id) {
        text(id, R.style.TextAppearance_Riddle_Body, 0, 8);
    }

    private EditText field(int id, String value, int hint) {
        text(id, R.style.TextAppearance_Riddle_Field, 10, 0);
        EditText field = (EditText) getLayoutInflater().inflate(R.layout.field, form, false);
        field.setSingleLine(true);
        field.setText(value);
        if (hint != 0) field.setHint(hint);
        form.addView(field);
        return field;
    }

    private CheckBox check(int id, boolean checked) {
        CheckBox box = (CheckBox) getLayoutInflater().inflate(R.layout.checkbox, form, false);
        box.setText(id);
        box.setChecked(checked);
        box.setPadding(0, dp(4), 0, 0);
        form.addView(box);
        return box;
    }

    private RadioButton radio(RadioGroup group, int id, boolean checked) {
        RadioButton radio = (RadioButton) getLayoutInflater().inflate(R.layout.radio, group, false);
        radio.setId(View.generateViewId());
        radio.setText(id);
        radio.setPadding(0, dp(4), 0, 0);
        group.addView(radio);
        if (checked) group.check(radio.getId());
        return radio;
    }

    private Button button(LinearLayout parent, int id, int background, View.OnClickListener click) {
        Button b = (Button) getLayoutInflater().inflate(R.layout.button, parent, false);
        b.setText(id);
        b.setBackgroundResource(background);
        b.setStateListAnimator(null);
        if (background != R.drawable.button_primary) b.setTextColor(getColorStateList(R.color.button_text_ink));
        b.setPadding(dp(16), 0, dp(16), 0);
        b.setOnClickListener(click);
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) b.getLayoutParams();
        params.rightMargin = dp(8);
        parent.addView(b);
        return b;
    }
}
