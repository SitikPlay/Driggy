/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Экран выбора региона написан независимо; использует каталог регионов из MargyT.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Полноэкранное окно выбора региона внутри TikTok (143 страны) в стиле Material 3 / TikTok.
 * Заменяет системное всплывающее диалоговое окно Android.
 */
public final class DriggyRegionActivity extends Activity {

    private DriggyMd3.Palette m3;
    private String activeIso;
    private final List<RegionCatalog.RegionEntry> filtered = new ArrayList<RegionCatalog.RegionEntry>();
    private RegionAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        try {
            AppContext.init(getApplicationContext());
            DriggyThemeSkin skin = DriggyThemeSkin.remembered(this);
            setTheme(skin.dark
                    ? android.R.style.Theme_Material_NoActionBar
                    : android.R.style.Theme_Material_Light_NoActionBar);
            super.onCreate(savedInstanceState);

            activeIso = DriggyConfig.regionIso();
            m3 = DriggyMd3.Palette.build(this, skin.dark, AccentHook.colour());
            configureSystemBars();

            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(m3.surface);
            root.setFitsSystemWindows(true);

            root.addView(buildTopBar());
            root.addView(buildSearchBox());

            ListView listView = new ListView(this);
            listView.setDivider(null);
            listView.setDividerHeight(0);
            listView.setClipToPadding(false);
            listView.setPadding(dp(16), dp(4), dp(16), dp(24));
            adapter = new RegionAdapter();
            listView.setAdapter(adapter);
            applyFilter("");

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
            root.setLayoutAnimation(null);
            root.setAlpha(0f);
            root.setTranslationY(dp(18));
            setContentView(root);
            root.animate().alpha(1f).translationY(0f).setDuration(220L).start();
        } catch (Throwable t) {
            Log.e("DriggyUI", "Ошибка инициализации DriggyRegionActivity", t);
            try {
                finish();
            } catch (Throwable ignored) {
            }
        }
    }

    private void selectRegion(RegionCatalog.RegionEntry picked) {
        DriggyConfig.setRegionCountry(picked.iso);
        setResult(RESULT_OK);
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    private void configureSystemBars() {
        Window window = getWindow();
        if (window == null) return;
        window.setStatusBarColor(m3.surface);
        window.setNavigationBarColor(m3.surface);
        if (Build.VERSION.SDK_INT >= 23) {
            View decor = window.getDecorView();
            int vis = decor.getSystemUiVisibility();
            if (!m3.dark) {
                decor.setSystemUiVisibility(vis | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
            } else {
                decor.setSystemUiVisibility(vis & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
            }
        }
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(10), dp(16), dp(8));

        DriggyMd3.ShapeView backBtn = new DriggyMd3.ShapeView(
                this,
                m3.expressive ? DriggyMd3.ShapeKind.SQUIRCLE : DriggyMd3.ShapeKind.SOFT_HEX,
                m3.surfaceContainer,
                0,
                DriggyMd3.GlyphKind.BACK,
                m3.onSurface
        );
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        DriggyMd3.attachPressMotion(backBtn);
        bar.addView(backBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(14);

        TextView title = new TextView(this);
        title.setText("Выбор региона");
        title.setTextColor(m3.onSurface);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titles.addView(title);

        TextView sub = new TextView(this);
        sub.setText(RegionCatalog.ENTRIES.length + " стран  •  локальный SIM и MCC/MNC");
        sub.setTextColor(m3.onSurfaceVariant);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        titles.addView(sub);

        bar.addView(titles, tLp);
        if (DriggyConfig.isRegionEnabled()) {
            TextView resetBtn = DriggyMd3.makeTonalButton(this, m3, "Сбросить", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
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

    private View buildSearchBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(14), dp(4), dp(12), dp(4));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(m3.surfaceContainerLow);
        bg.setCornerRadius(dp(m3.expressive ? 24 : 12));
        bg.setStroke(Math.max(1, dp(1)), m3.outlineVariant);
        box.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(16);
        lp.rightMargin = dp(16);
        lp.bottomMargin = dp(10);
        box.setLayoutParams(lp);

        final EditText search = new EditText(this);
        search.setBackground(null);
        search.setHint("Поиск по стране, ISO (nl, us, kz) или оператору");
        search.setHintTextColor(m3.onSurfaceVariant);
        search.setTextColor(m3.onSurface);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        search.setSingleLine(true);
        search.setPadding(dp(4), dp(10), dp(8), dp(10));
        box.addView(search, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView clearBtn = new TextView(this);
        clearBtn.setText("✕");
        clearBtn.setTextColor(m3.onSurfaceVariant);
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        clearBtn.setMinWidth(dp(48));
        clearBtn.setMinHeight(dp(48));
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        clearBtn.setVisibility(View.GONE);
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                search.setText("");
            }
        });
        box.addView(clearBtn);

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                String q = s.toString();
                clearBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                applyFilter(q);
            }
        });

        return box;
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
        adapter.notifyDataSetChanged();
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

            LinearLayout row = new LinearLayout(DriggyRegionActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(11), dp(14), dp(11));

            int outerRadius = m3.expressive ? 20 : 12;
            int innerRadius = m3.expressive ? 6 : 2;
            row.setBackground(DriggyMd3.groupedCardDrawable(
                    position,
                    filtered.size(),
                    selected ? m3.primaryContainer : m3.surfaceContainerLow,
                    selected ? m3.primary : m3.outlineVariant,
                    density(),
                    outerRadius,
                    innerRadius
            ));

            LinearLayout.LayoutParams wrapLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wrapLp.bottomMargin = dp(3);

            LinearLayout container = new LinearLayout(DriggyRegionActivity.this);
            container.setOrientation(LinearLayout.VERTICAL);
            container.setPadding(0, 0, 0, dp(3));

            TextView badge = new TextView(DriggyRegionActivity.this);
            String flag = RegionCatalog.flagEmoji(entry.iso);
            badge.setText(flag.isEmpty() ? entry.iso.toUpperCase(Locale.ROOT) : flag);
            badge.setGravity(Gravity.CENTER);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, flag.isEmpty() ? 12.5f : 21f);
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            badge.setTextColor(selected ? m3.onPrimaryContainer : m3.onSecondaryContainer);
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setColor(selected ? m3.primaryContainer : m3.surfaceContainer);
            badgeBg.setCornerRadius(dp(m3.expressive ? 14 : 10));
            badge.setBackground(badgeBg);
            row.addView(badge, new LinearLayout.LayoutParams(dp(42), dp(42)));

            LinearLayout col = new LinearLayout(DriggyRegionActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            colLp.leftMargin = dp(12);

            TextView name = new TextView(DriggyRegionActivity.this);
            name.setText(entry.displayName + " (" + entry.iso.toUpperCase(Locale.ROOT) + ")");
            name.setTextColor(selected ? m3.onPrimaryContainer : m3.onSurface);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            col.addView(name);

            TextView meta = new TextView(DriggyRegionActivity.this);
            meta.setText(entry.carrier + "  •  MCC/MNC: " + entry.mccmnc);
            meta.setTextColor(selected ? m3.onPrimaryContainer : m3.onSurfaceVariant);
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            col.addView(meta);
            row.addView(col, colLp);

            if (selected) {
                DriggyMd3.ShapeView check = new DriggyMd3.ShapeView(
                        DriggyRegionActivity.this,
                        m3.expressive ? DriggyMd3.ShapeKind.SCALLOP : DriggyMd3.ShapeKind.SQUIRCLE,
                        m3.primary,
                        0,
                        DriggyMd3.GlyphKind.CHECK,
                        m3.onPrimary
                );
                row.addView(check, new LinearLayout.LayoutParams(dp(30), dp(30)));
            }

            container.addView(row, wrapLp);
            DriggyMd3.attachPressMotion(row);
            return container;
        }
    }

    private float density() {
        return getResources().getDisplayMetrics().density;
    }

    private int dp(int value) {
        return Math.round(value * density());
    }
}
