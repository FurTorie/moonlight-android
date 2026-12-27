package com.limelight.preferences;

import android.content.Intent;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;

import com.limelight.R;

import java.text.Normalizer;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Splits the settings into sections, with a search field.
 * <p>
 * All preferences stay in a single screen and only their visibility changes. Dependencies and
 * findPreference() therefore keep working across sections.
 */
class SettingsNavigator {
    private static final String EXTRA_SECTION = "settings_section";
    private static final int TWO_PANE_MIN_WIDTH_DP = 700;
    private static final int NAVIGATION_WIDTH_DP = 310;

    private final PreferenceFragmentCompat fragment;
    private final LinearLayout root;
    private final View navigation;
    private final View sectionScroll;
    private final View content;
    private final View back;
    private final TextView contentTitle;
    private final View noResult;
    private final EditText search;
    private final Map<SettingsSection, View> rows = new EnumMap<>(SettingsSection.class);
    // Hidden by the screen itself, for instance in the profile editor
    private final Set<Preference> alwaysHidden = new HashSet<>();

    private final OnBackPressedCallback backCallback = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            goBack();
        }
    };

    private SettingsSection section;
    private String query = "";
    private boolean twoPane;

    SettingsNavigator(PreferenceFragmentCompat fragment, LayoutInflater inflater, ViewGroup container, View preferenceList) {
        this.fragment = fragment;

        root = (LinearLayout) inflater.inflate(R.layout.settings_navigation, container, false);
        navigation = root.findViewById(R.id.settings_navigation);
        sectionScroll = root.findViewById(R.id.settings_section_scroll);
        content = root.findViewById(R.id.settings_content);
        back = root.findViewById(R.id.settings_back);
        contentTitle = root.findViewById(R.id.settings_content_title);
        noResult = root.findViewById(R.id.settings_no_result);
        search = root.findViewById(R.id.settings_search);
        ((ViewGroup) root.findViewById(R.id.settings_list)).addView(preferenceList, 0);

        PreferenceGroup screen = fragment.getPreferenceScreen();
        for (int i = 0; i < screen.getPreferenceCount(); i++) {
            PreferenceGroup group = (PreferenceGroup) screen.getPreference(i);
            for (int j = 0; j < group.getPreferenceCount(); j++) {
                group.getPreference(j).setSingleLineTitle(false);
                if (!group.getPreference(j).isVisible()) {
                    alwaysHidden.add(group.getPreference(j));
                }
            }
        }

        LinearLayout sections = root.findViewById(R.id.settings_sections);
        for (SettingsSection candidate : SettingsSection.values()) {
            if (!hasPreferences(candidate)) {
                continue;
            }
            View row = inflater.inflate(R.layout.settings_section_row, sections, false);
            ((ImageView) row.findViewById(R.id.section_icon)).setImageResource(candidate.icon);
            ((TextView) row.findViewById(R.id.section_title)).setText(candidate.title);
            ((TextView) row.findViewById(R.id.section_summary)).setText(candidate.summary);
            row.setOnClickListener(v -> open(candidate));
            sections.addView(row);
            rows.put(candidate, row);
        }

        // The settings are recreated after some changes; come back to the same place
        String saved = fragment.requireActivity().getIntent().getStringExtra(EXTRA_SECTION);
        for (SettingsSection candidate : rows.keySet()) {
            if (candidate.name().equals(saved)) {
                section = candidate;
            }
        }

        back.setOnClickListener(v -> goBack());
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                query = normalize(s.toString()).trim();
                update();
            }
        });
        updateWidth();
    }

    View getView() {
        return root;
    }

    OnBackPressedCallback getBackCallback() {
        return backCallback;
    }

    void updateWidth() {
        twoPane = fragment.getResources().getConfiguration().screenWidthDp >= TWO_PANE_MIN_WIDTH_DP;
        update();
    }

    /** Returns to the section list, or false if it is already visible. */
    boolean goBack() {
        if (!query.isEmpty()) {
            search.setText("");
            return true;
        }
        if (!twoPane && section != null) {
            setSection(null);
            update();
            return true;
        }
        return false;
    }

    private void open(SettingsSection target) {
        setSection(target);
        if (query.isEmpty()) {
            update();
        } else {
            search.setText("");
        }
        search.clearFocus();
        // Visibility changes are applied asynchronously by the list
        fragment.getListView().post(() -> {
            if (fragment.getView() != null) {
                fragment.getListView().scrollToPosition(0);
            }
        });
    }

    private void setSection(SettingsSection target) {
        section = target;
        Intent intent = fragment.requireActivity().getIntent();
        if (target == null) {
            intent.removeExtra(EXTRA_SECTION);
        } else {
            intent.putExtra(EXTRA_SECTION, target.name());
        }
    }

    private boolean hasPreferences(SettingsSection candidate) {
        for (String key : candidate.groups) {
            PreferenceGroup group = fragment.findPreference(key);
            if (group == null) {
                continue;
            }
            for (int i = 0; i < group.getPreferenceCount(); i++) {
                if (!alwaysHidden.contains(group.getPreference(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    private void update() {
        boolean searching = !query.isEmpty();
        SettingsSection shown = section;
        if (shown == null && twoPane && !rows.isEmpty()) {
            shown = rows.keySet().iterator().next();
        }

        boolean anyVisible = filter(searching ? null : shown);

        boolean showContent = twoPane || searching || section != null;
        boolean showNavigation = twoPane || searching || section == null;
        navigation.setVisibility(showNavigation ? View.VISIBLE : View.GONE);
        sectionScroll.setVisibility(twoPane || !searching ? View.VISIBLE : View.GONE);
        content.setVisibility(showContent ? View.VISIBLE : View.GONE);
        noResult.setVisibility(searching && !anyVisible ? View.VISIBLE : View.GONE);
        back.setVisibility(!twoPane && !searching ? View.VISIBLE : View.GONE);
        contentTitle.setVisibility(searching && !twoPane ? View.GONE : View.VISIBLE);
        if (searching) {
            contentTitle.setText(R.string.settings_results);
        } else if (shown != null) {
            contentTitle.setText(shown.title);
        }
        for (Map.Entry<SettingsSection, View> row : rows.entrySet()) {
            row.getValue().setActivated(twoPane && !searching && row.getKey() == shown);
        }

        float density = fragment.getResources().getDisplayMetrics().density;
        root.setOrientation(twoPane ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        navigation.setLayoutParams(twoPane ?
                new LinearLayout.LayoutParams(Math.round(NAVIGATION_WIDTH_DP * density), ViewGroup.LayoutParams.MATCH_PARENT) :
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        searching ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT));
        content.setLayoutParams(twoPane ?
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1) :
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        backCallback.setEnabled(searching || (!twoPane && section != null));
    }

    /** Shows one section, or the search results if it is null. */
    private boolean filter(SettingsSection shown) {
        boolean anyVisible = false;
        PreferenceGroup screen = fragment.getPreferenceScreen();
        for (int i = 0; i < screen.getPreferenceCount(); i++) {
            PreferenceGroup group = (PreferenceGroup) screen.getPreference(i);
            boolean groupMatches = shown != null ? shown.contains(group.getKey()) :
                    !query.isEmpty() && matches(group.getTitle());
            boolean groupVisible = false;
            for (int j = 0; j < group.getPreferenceCount(); j++) {
                Preference preference = group.getPreference(j);
                boolean visible = !alwaysHidden.contains(preference) && (groupMatches ||
                        (shown == null && !query.isEmpty() &&
                                (matches(preference.getTitle()) || matches(preference.getSummary()))));
                preference.setVisible(visible);
                groupVisible |= visible;
            }
            group.setVisible(groupVisible);
            anyVisible |= groupVisible;
        }
        return anyVisible;
    }

    private boolean matches(CharSequence text) {
        if (TextUtils.isEmpty(text)) {
            return false;
        }
        String normalized = normalize(text.toString());
        for (String word : query.split("\\s+")) {
            if (!normalized.contains(word)) {
                return false;
            }
        }
        return true;
    }

    /** Ignores case and accents, so that "debit" finds "Débit". */
    static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFD)
                .replaceAll("\\p{Mn}+", "")
                .toLowerCase(Locale.ROOT);
    }
}
