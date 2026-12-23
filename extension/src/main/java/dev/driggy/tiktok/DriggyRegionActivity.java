/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Экран выбора региона написан независимо; использует каталог регионов Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Layout;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Полноэкранный выбор региона внутри TikTok (230 стран), оформленный через единый слой тем {@link DriggyUiTheme}.
 */
public final class DriggyRegionActivity extends Activity {

    private DriggyUiTheme.Spec spec;
    private String activeIso;
    private String searchQuery = "";
    private Object backCallbackToken;
    private final List<RegionCatalog.RegionEntry> filtered = new ArrayList<RegionCatalog.RegionEntry>();
    private RegionAdapter adapter;
    private final Runnable themeObserver = new Runnable() {
        @Override
        public void run() {
            if (!isFinishing() && !isDestroyed()) {
                renderScreen();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        try {
            AppContext.init(getApplicationContext());
            DriggyThemeSkin skin = DriggyThemeSkin.remembered(this);
            setTheme(skin.dark
                    ? android.R.style.Theme_Material_NoActionBar
                    : android.R.style.Theme_Material_Light_NoActionBar);
            super.onCreate(savedInstanceState);

            if (savedInstanceState != null) {
                activeIso = savedInstanceState.getString("active_iso", DriggyConfig.regionIso());
                searchQuery = savedInstanceState.getString("search_query", "");
            } else {
                activeIso = DriggyConfig.regionIso();
            }
            DriggyUiTheme.addThemeListener(themeObserver);
            backCallbackToken = DriggyUiTheme.registerPredictiveBack(this, new Runnable() {
                @Override
                public void run() {
                    handleBackPressed();
                }
            });
            renderScreen();
        } catch (Throwable t) {
            Log.e("DriggyUI", "Ошибка инициализации экрана выбора региона", t);
            try {
                finish();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("active_iso", activeIso != null ? activeIso : "");
        outState.putString("search_query", searchQuery != null ? searchQuery : "");
    }

    @Override
    protected void onDestroy() {
        DriggyUiTheme.unregisterPredictiveBack(this, backCallbackToken);
        backCallbackToken = null;
        DriggyUiTheme.removeThemeListener(themeObserver);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        handleBackPressed();
    }

    private void handleBackPressed() {
        DriggyMd3.hideSoftInput(getWindow() != null ? getWindow().getDecorView() : null);
        setResult(RESULT_CANCELED);
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    private void renderScreen() {
        spec = DriggyUiTheme.resolve(this);
        DriggyUiTheme.configureSystemBars(this, spec);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(spec.surface);
        root.setFitsSystemWindows(true);

        root.addView(buildTopBar());

        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.VERTICAL);
        searchWrap.setPadding(dp(16), dp(2), dp(16), dp(6));
        searchWrap.addView(DriggyUiTheme.makeSearchField(
                this,
                spec,
                "Поиск страны или кода (nl, us, kz)",
                searchQuery,
                new DriggyUiTheme.SearchListener() {
                    @Override
                    public void onQueryChanged(String query) {
                        searchQuery = query != null ? query : "";
                        applyFilter(searchQuery);
                    }
                }
        ));
        root.addView(searchWrap);

        ListView listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setClipToPadding(false);
        listView.setPadding(dp(16), dp(4), dp(16), dp(24));
        adapter = new RegionAdapter();
        listView.setAdapter(adapter);
        applyFilter(searchQuery);

        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < filtered.size()) {
                    selectRegion(filtered.get(position));
                }
            }
        });

        root.addView(listView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        DriggyUiTheme.applySelectedFont(this, root);
        setContentView(root);
    }

    private void selectRegion(RegionCatalog.RegionEntry picked) {
        DriggyMd3.hideSoftInput(getWindow() != null ? getWindow().getDecorView() : null);
        DriggyConfig.setRegionCountry(picked.iso);
        setResult(RESULT_OK);
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(16), dp(8));

        View backBtn = DriggyUiTheme.makeIconBadge(
                this,
                spec,
                DriggyUiTheme.IconKind.BACK,
                spec.standard ? Color.TRANSPARENT : spec.cardAlt,
                spec.text,
                40
        );
        LinearLayout backWrap = new LinearLayout(this);
        backWrap.setGravity(Gravity.CENTER);
        backWrap.setMinimumWidth(dp(48));
        backWrap.setMinimumHeight(dp(48));
        backWrap.addView(backBtn, new LinearLayout.LayoutParams(dp(spec.standard ? 24 : 40), dp(spec.standard ? 24 : 40)));
        backWrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                handleBackPressed();
            }
        });
        bar.addView(backWrap, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(8);

        TextView title = new TextView(this);
        title.setText("Выбор региона");
        title.setTextColor(spec.text);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titles.addView(title);

        TextView sub = new TextView(this);
        sub.setText(RegionCatalog.ENTRIES.length + " стран • меняется локально");
        sub.setTextColor(spec.mutedText);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        titles.addView(sub);

        bar.addView(titles, tLp);
        if (DriggyConfig.isRegionEnabled()) {
            TextView resetBtn = DriggyUiTheme.makeTonalButton(this, spec, "Сбросить", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    DriggyMd3.hideSoftInput(getWindow() != null ? getWindow().getDecorView() : null);
                    DriggyConfig.setRegionEnabled(false);
                    setResult(RESULT_OK);
                    finish();
                    overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
                }
            });
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.leftMargin = dp(8);
            bar.addView(resetBtn, rLp);
        }
        return bar;
    }

    private void applyFilter(String queryRaw) {
        String q = queryRaw == null ? "" : queryRaw.trim().toLowerCase(Locale.ROOT);
        filtered.clear();
        for (RegionCatalog.RegionEntry entry : RegionCatalog.ENTRIES) {
            if (q.isEmpty()
                    || entry.displayName.toLowerCase(Locale.ROOT).contains(q)
                    || entry.iso.toLowerCase(Locale.ROOT).contains(q)
                    || entry.carrier.toLowerCase(Locale.ROOT).contains(q)
                    || entry.mccmnc.contains(q)) {
                filtered.add(entry);
            }
        }
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private final class RegionAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return filtered.size();
        }

        @Override
        public Object getItem(int position) {
            return filtered.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RegionCatalog.RegionEntry entry = filtered.get(position);
            boolean selected = entry.iso.equalsIgnoreCase(activeIso);

            LinearLayout container = new LinearLayout(DriggyRegionActivity.this);
            container.setOrientation(LinearLayout.VERTICAL);
            container.setPadding(0, 0, 0, dp(spec.standard ? 2 : 3));

            LinearLayout row = new LinearLayout(DriggyRegionActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(56));
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            row.setBackground(DriggyUiTheme.makeGroupedRowRippleBackground(
                    DriggyRegionActivity.this,
                    spec,
                    position,
                    filtered.size(),
                    selected
            ));

            TextView badge = new TextView(DriggyRegionActivity.this);
            String flag = RegionCatalog.flagEmoji(entry.iso);
            badge.setText(flag.isEmpty() ? entry.iso.toUpperCase(Locale.ROOT) : flag);
            badge.setGravity(Gravity.CENTER);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, flag.isEmpty() ? 12.5f : 20f);
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            badge.setTextColor(selected ? spec.onPrimaryContainer : spec.text);
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setColor(selected ? spec.primaryContainer : spec.cardAlt);
            badgeBg.setCornerRadius(dp(spec.standard ? 10 : 20));
            badge.setBackground(badgeBg);
            row.addView(badge, new LinearLayout.LayoutParams(dp(40), dp(40)));

            LinearLayout col = new LinearLayout(DriggyRegionActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            colLp.leftMargin = dp(12);

            TextView name = new TextView(DriggyRegionActivity.this);
            name.setText(entry.displayName + " (" + entry.iso.toUpperCase(Locale.ROOT) + ")");
            name.setTextColor(selected ? spec.onPrimaryContainer : spec.text);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            if (Build.VERSION.SDK_INT >= 23) {
                name.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
            }
            col.addView(name);

            TextView meta = new TextView(DriggyRegionActivity.this);
            meta.setText(entry.carrier);
            meta.setTextColor(selected ? spec.onPrimaryContainer : spec.mutedText);
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            col.addView(meta);
            row.addView(col, colLp);

            if (selected) {
                View check = DriggyUiTheme.makeIconBadge(
                        DriggyRegionActivity.this,
                        spec,
                        DriggyUiTheme.IconKind.CHECK,
                        spec.accent,
                        spec.onAccent,
                        28
                );
                row.addView(check, new LinearLayout.LayoutParams(dp(28), dp(28)));
            }

            container.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return container;
        }
    }

    private int dp(int value) {
        return DriggyUiTheme.dp(this, value);
    }
}
