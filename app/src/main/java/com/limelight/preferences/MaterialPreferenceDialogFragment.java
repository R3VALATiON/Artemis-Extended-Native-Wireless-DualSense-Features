package com.limelight.preferences;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.DialogPreference;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.PreferenceDialogFragmentCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * Builds the preference dialogs for list and text choices with the app's Material 3
 * alert dialog theme instead of the stock Android dialog used by the bundled
 * PreferenceDialogFragmentCompat.
 */
public class MaterialPreferenceDialogFragment extends PreferenceDialogFragmentCompat {
    static final String ARG_KEY = "key";
    private static final String STATE_INDEX = "MaterialPreferenceDialog.index";
    private static final String STATE_TEXT = "MaterialPreferenceDialog.text";

    private CharSequence[] entries;
    private CharSequence[] entryValues;
    private int clickedIndex = -1;
    private EditText editText;
    private CharSequence editTextValue;

    public static MaterialPreferenceDialogFragment newInstance(String key) {
        MaterialPreferenceDialogFragment fragment = new MaterialPreferenceDialogFragment();
        Bundle args = new Bundle(1);
        args.putString(ARG_KEY, key);
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        DialogPreference preference = getPreference();
        if (preference instanceof ListPreference) {
            ListPreference listPreference = (ListPreference) preference;
            entries = listPreference.getEntries();
            entryValues = listPreference.getEntryValues();
            clickedIndex = listPreference.findIndexOfValue(listPreference.getValue());
            if (savedInstanceState != null) {
                clickedIndex = savedInstanceState.getInt(STATE_INDEX, clickedIndex);
            }
        } else if (preference instanceof EditTextPreference) {
            EditTextPreference editTextPreference = (EditTextPreference) preference;
            editTextValue = editTextPreference.getText();
            if (savedInstanceState != null) {
                editTextValue = savedInstanceState.getCharSequence(STATE_TEXT, editTextValue);
            }
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_INDEX, clickedIndex);
        outState.putCharSequence(STATE_TEXT, editTextValue);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        DialogPreference preference = getPreference();
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(requireContext());
        builder.setTitle(preference.getDialogTitle() != null
                ? preference.getDialogTitle() : preference.getTitle());
        if (preference.getDialogIcon() != null) {
            builder.setIcon(preference.getDialogIcon());
        }
        builder.setPositiveButton(preference.getPositiveButtonText(), this);
        builder.setNegativeButton(preference.getNegativeButtonText(), this);

        if (preference instanceof ListPreference) {
            ListPreference listPreference = (ListPreference) preference;
            if (entries == null || entryValues == null) {
                entries = listPreference.getEntries();
                entryValues = listPreference.getEntryValues();
            }
            // One tap both chooses the entry and confirms it, matching the stock
            // AndroidX list preference dialog.
            builder.setSingleChoiceItems(entries, clickedIndex, (dialog, which) -> {
                clickedIndex = which;
                MaterialPreferenceDialogFragment.this.onClick(dialog, DialogInterface.BUTTON_POSITIVE);
                dialog.dismiss();
            });
        } else if (preference instanceof EditTextPreference) {
            View contentView = onCreateDialogView(requireContext());
            if (contentView != null) {
                onBindDialogView(contentView);
                builder.setView(contentView);
            } else {
                builder.setMessage(preference.getDialogMessage());
            }
        } else if (preference.getDialogMessage() != null) {
            builder.setMessage(preference.getDialogMessage());
        }

        onPrepareDialogBuilder(builder);
        AlertDialog dialog = builder.create();

        if (needInputMethod()) {
            Window window = dialog.getWindow();
            if (window != null) {
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            }
            dialog.setOnShowListener(d -> showInputMethod());
        }

        return dialog;
    }

    @Nullable
    @Override
    protected View onCreateDialogView(Context context) {
        DialogPreference preference = getPreference();
        int layoutRes = preference.getDialogLayoutResource();
        if (layoutRes == 0 && preference instanceof EditTextPreference) {
            layoutRes = androidx.preference.R.layout.preference_dialog_edittext;
        }
        if (layoutRes == 0) {
            return null;
        }
        return LayoutInflater.from(context).inflate(layoutRes, null);
    }

    @Override
    protected void onBindDialogView(View view) {
        super.onBindDialogView(view);

        EditText edit = view.findViewById(android.R.id.edit);
        if (edit == null) {
            throw new IllegalStateException("Dialog view must contain an EditText with id @android:id/edit");
        }
        editText = edit;
        editText.requestFocus();
        editText.setText(editTextValue);
        editText.setSelection(editText.getText().length());

        EditTextPreference preference = (EditTextPreference) getPreference();
        applyEditTextListener(preference, editText);
    }

    /**
     * EditTextPreference only exposes its input type / length listener from inside
     * the androidx.preference package. Use it here when present so the text dialogs
     * keep the same numeric and length restrictions as before.
     */
    private static void applyEditTextListener(EditTextPreference preference, EditText edit) {
        try {
            java.lang.reflect.Method getter = EditTextPreference.class
                    .getDeclaredMethod("getOnBindEditTextListener");
            getter.setAccessible(true);
            Object listener = getter.invoke(preference);
            if (listener instanceof EditTextPreference.OnBindEditTextListener) {
                ((EditTextPreference.OnBindEditTextListener) listener).onBindEditText(edit);
            }
        } catch (Exception e) {
            // Best effort only. The value is still validated when the dialog is confirmed.
        }
    }

    @Override
    protected boolean needInputMethod() {
        return editText != null;
    }

    @Override
    protected void scheduleShowSoftInput() {
        showInputMethod();
    }

    private void showInputMethod() {
        if (editText == null) {
            return;
        }
        editText.requestFocus();
        InputMethodManager imm = (InputMethodManager) requireContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    @Override
    public void onDialogClosed(boolean positiveResult) {
        DialogPreference preference = getPreference();

        if (preference instanceof ListPreference) {
            ListPreference listPreference = (ListPreference) preference;
            if (positiveResult && clickedIndex >= 0 && entryValues != null
                    && clickedIndex < entryValues.length) {
                String value = entryValues[clickedIndex].toString();
                if (listPreference.callChangeListener(value)) {
                    listPreference.setValue(value);
                }
            }
        } else if (preference instanceof EditTextPreference) {
            EditTextPreference editTextPreference = (EditTextPreference) preference;
            if (positiveResult && editText != null) {
                String value = editText.getText().toString();
                if (editTextPreference.callChangeListener(value)) {
                    editTextPreference.setText(value);
                }
            }
        }
    }
}
