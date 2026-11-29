package app.abe.nmexport;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** "Saved downloads": every finished download, whether it already has a copy in Movies/NetMirror, and a button to make one. */
public final class LibraryActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Rows.Row> rows = new ArrayList<>();
    private final Map<String, String> names = new java.util.concurrent.ConcurrentHashMap<>();
    private TextView status;
    private BaseAdapter adapter;
    private boolean visible;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            if (!visible) {
                return;
            }
            load();
            handler.postDelayed(this, 2500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Exporter.init(getApplicationContext());
        final int pad = (int) (16 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Saved downloads");
        title.setTextSize(22);
        root.addView(title);

        TextView where = new TextView(this);
        where.setText("Finished downloads are copied to Movies/" + Exporter.DIR + " in your storage. "
                + "The app keeps its own copy too.");
        where.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(where);

        Switch auto = new Switch(this);
        auto.setText("Save new downloads automatically");
        auto.setChecked(Prefs.auto(this));
        auto.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton v, boolean on) {
                Prefs.setAuto(LibraryActivity.this, on);
            }
        });
        root.addView(auto);

        Button all = new Button(this);
        all.setText("Save everything not saved yet");
        all.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                for (Rows.Row r : rows) {
                    if (!Prefs.isSaved(LibraryActivity.this, r.id)) {
                        Exporter.enqueue(LibraryActivity.this, r.id, true);
                    }
                }
                load();
            }
        });
        root.addView(all);

        Button logBtn = new Button(this);
        logBtn.setText("Show log");
        logBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TextView tv = new TextView(LibraryActivity.this);
                tv.setText(L.recent().isEmpty() ? "(nothing logged since the app started)" : L.recent());
                tv.setTextIsSelectable(true);
                tv.setTextSize(11);
                tv.setPadding(pad, pad, pad, pad);
                android.widget.ScrollView sv = new android.widget.ScrollView(LibraryActivity.this);
                sv.addView(tv);
                new android.app.AlertDialog.Builder(LibraryActivity.this).setTitle("Export log").setView(sv)
                        .setPositiveButton("Close", null).show();
            }
        });
        root.addView(logBtn);

        status = new TextView(this);
        status.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(status);

        ListView list = new ListView(this);
        adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return rows.size();
            }

            @Override
            public Object getItem(int i) {
                return rows.get(i);
            }

            @Override
            public long getItemId(int i) {
                return i;
            }

            @Override
            public View getView(int i, View convert, ViewGroup parent) {
                return rowView(rows.get(i));
            }
        };
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private View rowView(final Rows.Row r) {
        final Context ctx = this;
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int p = (int) (8 * getResources().getDisplayMetrics().density);
        row.setPadding(0, p, 0, p);

        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(ctx);
        String n = names.get(r.id);
        name.setText(n != null ? n : "…");
        name.setTextSize(16);
        TextView info = new TextView(ctx);
        info.setTextSize(12);
        info.setTextColor(Color.GRAY);
        long size = r.contentLength > 0 ? r.contentLength : r.bytes;
        String sz = size > 0 ? Formatter.formatShortFileSize(ctx, size) : "";
        String err = Prefs.lastError(ctx, r.id);
        String state;
        if (r.id.equals(Exporter.currentId)) {
            state = "saving now…";
        } else if (Exporter.isQueuedOrRunning(r.id)) {
            state = "waiting to be saved";
        } else if (Prefs.isSaved(ctx, r.id)) {
            state = "saved to Movies/" + Exporter.DIR;
        } else if (err != null) {
            state = "failed: " + err;
        } else {
            state = "not saved yet";
        }
        info.setText((sz.isEmpty() ? "" : sz + " · ") + state);
        text.addView(name);
        text.addView(info);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btn = new Button(ctx);
        final String saved = Prefs.savedUri(ctx, r.id);
        if (r.id.equals(Exporter.currentId) || Exporter.isQueuedOrRunning(r.id)) {
            btn.setText("…");
            btn.setEnabled(false);
        } else if (saved != null) {
            btn.setText("Open");
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(saved), "video/*")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                    } catch (RuntimeException e) {
                        status.setText("No app to open it: " + e.getMessage());
                    }
                }
            });
        } else {
            btn.setText("Save");
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Exporter.enqueue(ctx, r.id, true);
                    load();
                }
            });
        }
        row.addView(btn);
        return row;
    }

    private void load() {
        final Context ctx = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Rows.Row> fresh = Rows.completed(ctx);
                for (Rows.Row r : fresh) {
                    if (!names.containsKey(r.id)) {
                        names.put(r.id, Titles.nameFor(ctx, r));
                    }
                }
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        rows.clear();
                        rows.addAll(fresh);
                        adapter.notifyDataSetChanged();
                        status.setText(fresh.isEmpty() ? "No finished downloads yet." : "");
                    }
                });
            }
        }, "nmexport-list").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        handler.post(refresh);
    }

    @Override
    protected void onPause() {
        visible = false;
        super.onPause();
    }
}
