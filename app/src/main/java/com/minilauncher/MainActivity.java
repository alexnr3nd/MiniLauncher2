package com.minilauncher;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Minimal text-only launcher: sorted app names + one search button. No icons, no deps. */
public class MainActivity extends Activity {

    private static final int FG = 0xFFE6E6E6;
    private static final int DIM = 0xFF808080;

    private static final class App {
        final String label, lower;
        final ComponentName cn;
        App(String label, ComponentName cn) {
            this.label = label;
            this.lower = label.toLowerCase(Locale.ROOT);
            this.cn = cn;
        }
    }

    private App[] all = new App[0];
    private App[] shown = all;
    private boolean dirty = true;   // force a rebuild on next refresh()
    private boolean started;
    private int lastSig;            // cheap fingerprint of the launchable-app set

    private ListView list;
    private TextView searchBtn;
    private EditText input;
    private BaseAdapter adapter;
    private InputMethodManager imm;
    private float dp;
    private int rowH;

    private final Runnable refreshTask = new Runnable() {
        @Override public void run() { refresh(); }
    };

    private final BroadcastReceiver pkgReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            dirty = true;
            if (started) { // debounce bursts (CHANGED fires several times)
                list.removeCallbacks(refreshTask);
                list.postDelayed(refreshTask, 500);
            }
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        rowH = (int) (36 * dp);
        imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        int padH = (int) (20 * dp), padV = (int) (10 * dp);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        // ---- app list (names only) ----
        list = new ListView(this);
        list.setDivider(null);
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        adapter = new BaseAdapter() {
            @Override public int getCount() { return shown.length; }
            @Override public Object getItem(int p) { return shown[p]; }
            @Override public long getItemId(int p) { return p; }
            @Override public View getView(int p, View v, ViewGroup g) {
                TextView t = (TextView) v;
                if (t == null) {
                    t = new TextView(MainActivity.this);
                    t.setTextColor(FG);
                    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                    t.setSingleLine(true);
                    t.setEllipsize(TextUtils.TruncateAt.END);
                    t.setGravity(Gravity.CENTER_VERTICAL);
                    t.setPadding(padH, 0, padH, 0);
                    t.setLayoutParams(new AbsListView.LayoutParams(-1, rowH));
                }
                t.setText(shown[p].label);
                return t;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((a, v, p, id) -> launch(shown[p]));
        list.setOnItemLongClickListener((a, v, p, id) -> {
            Uri u = Uri.fromParts("package", shown[p].cn.getPackageName(), null);
            hideSearch();
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, u));
            return true;
        });
        // Re-center whenever the list's size changes (keyboard open/close).
        list.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> center());
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));

        // ---- bottom bar: search button <-> input ----
        FrameLayout bar = new FrameLayout(this);

        searchBtn = new TextView(this);
        searchBtn.setText("SEARCH");
        searchBtn.setTextColor(DIM);
        searchBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        searchBtn.setGravity(Gravity.CENTER);
        searchBtn.setPadding(padH, padV + (int) (6 * dp), padH, padV + (int) (6 * dp));
        searchBtn.setOnClickListener(v -> showSearch());
        bar.addView(searchBtn, new FrameLayout.LayoutParams(-1, -2));

        input = new EditText(this);
        input.setVisibility(View.GONE);
        input.setBackground(null);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setTextColor(FG);
        input.setHintTextColor(DIM);
        input.setHint("search");
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        input.setPadding(padH, padV, padH, padV);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) { filter(e.toString()); }
        });
        input.setOnEditorActionListener((v, action, e) -> {
            if (shown.length > 0) launch(shown[0]);
            return true;
        });
        bar.addView(input, new FrameLayout.LayoutParams(-1, -2));

        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_REPLACED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED); // enable/disable (freeze/unfreeze)
        f.addDataScheme("package");
        registerReceiver(pkgReceiver, f);
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        refresh(); // catches anything the broadcasts missed
    }

    @Override
    protected void onStop() {
        started = false;
        list.removeCallbacks(refreshTask);
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent intent) { // Home pressed while already open
        super.onNewIntent(intent);
        hideSearch();
        list.setSelection(0);
        refresh();
    }

    @Override
    public void onBackPressed() { hideSearch(); } // a launcher never finishes

    @Override
    protected void onDestroy() {
        unregisterReceiver(pkgReceiver);
        super.onDestroy();
    }

    // ---------------- logic ----------------

    /** Cheap check (no label loading); rebuilds only if the app set changed or dirty. */
    private void refresh() {
        PackageManager pm = getPackageManager();
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> l = pm.queryIntentActivities(q, 0);

        int sig = l.size();
        for (ResolveInfo r : l) {
            ActivityInfo ai = r.activityInfo;
            sig += 31 * ai.packageName.hashCode() + ai.name.hashCode();
        }
        if (!dirty && sig == lastSig) return;
        dirty = false;
        lastSig = sig;

        App[] a = new App[l.size()];
        for (int i = 0; i < a.length; i++) {
            ActivityInfo ai = l.get(i).activityInfo;
            a[i] = new App(l.get(i).loadLabel(pm).toString(),
                    new ComponentName(ai.packageName, ai.name));
        }
        Arrays.sort(a, (x, y) -> x.lower.compareTo(y.lower));
        all = a;
        filter(input.getText().toString());
    }

    private void filter(String q) {
        q = q.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            shown = all;
        } else {
            App[] tmp = new App[all.length];
            int n = 0;
            for (App a : all) if (a.lower.startsWith(q)) tmp[n++] = a;
            for (App a : all) if (!a.lower.startsWith(q) && a.lower.contains(q)) tmp[n++] = a;
            shown = Arrays.copyOf(tmp, n);
        }
        adapter.notifyDataSetChanged();
        list.setSelection(0);
        center();
    }

    /** If the results don't fill the list, push them to the vertical middle. */
    private void center() {
        int h = list.getHeight();
        int content = shown.length * rowH;
        int top = content < h ? (h - content) / 2 : 0;
        if (list.getPaddingTop() != top) list.setPadding(0, top, 0, 0);
    }

    private void launch(App a) {
        hideSearch();
        Intent i = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(a.cn)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(i);
        } catch (Exception e) { // app vanished or got disabled
            dirty = true;
            refresh();
        }
    }

    private void showSearch() {
        searchBtn.setVisibility(View.GONE);
        input.setVisibility(View.VISIBLE);
        input.requestFocus();
        imm.showSoftInput(input, 0);
    }

    private void hideSearch() {
        if (input.getVisibility() != View.VISIBLE) return;
        imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        input.setText("");
        input.setVisibility(View.GONE);
        searchBtn.setVisibility(View.VISIBLE);
    }
}
