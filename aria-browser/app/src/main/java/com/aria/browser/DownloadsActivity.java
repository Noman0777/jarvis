package com.aria.browser;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Downloads screen: live progress, speed, ETA, pause/resume, open, delete.
 * Polls the engine twice a second while visible.
 */
public class DownloadsActivity extends AppCompatActivity {

    static final int COLOR_BG = Color.parseColor("#F4F5F7");
    static final int COLOR_BAR = Color.parseColor("#FFFFFF");
    static final int COLOR_CARD = Color.parseColor("#FFFFFF");
    static final int COLOR_ACCENT = Color.parseColor("#FF7A00");
    static final int COLOR_TEXT = Color.parseColor("#222222");
    static final int COLOR_MUTED = Color.parseColor("#8A8F98");

    private DownloadEngine engine;
    private DownloadAdapter adapter;
    private TextView emptyView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            adapter.refresh();
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        engine = DownloadEngine.get(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(COLOR_BAR);
        header.setPadding(dp(8), dp(10), dp(8), dp(10));

        Button back = makeButton("<");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        header.addView(back);

        TextView title = new TextView(this);
        title.setText("Downloads");
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(8), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button clear = makeButton("Clear finished");
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                engine.clearFinished();
                adapter.refresh();
            }
        });
        header.addView(clear);
        root.addView(header);

        emptyView = new TextView(this);
        emptyView.setText("No downloads yet.\nFiles you download will appear here.");
        emptyView.setTextColor(COLOR_MUTED);
        emptyView.setTextSize(16);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(24), dp(48), dp(24), dp(24));
        root.addView(emptyView);

        RecyclerView list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new DownloadAdapter();
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        adapter.refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresher);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private Button makeButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(COLOR_ACCENT);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setAllCaps(false);
        return button;
    }

    private void openItem(DownloadEngine.Item item) {
        if (item.mediaUri == null) {
            Toast.makeText(this, "File is not ready yet", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(Uri.parse(item.mediaUri),
                item.mimeType == null ? "*/*" : item.mimeType);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "No app can open this file",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmDelete(final DownloadEngine.Item item) {
        new AlertDialog.Builder(this)
                .setTitle("Delete download?")
                .setMessage(item.fileName
                        + "\n\nThis removes it from the list. A completed file "
                        + "stays in Downloads/ARIA Browser.")
                .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        engine.delete(item);
                        adapter.refresh();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private final class DownloadAdapter extends RecyclerView.Adapter<DownloadAdapter.Holder> {
        final class Holder extends RecyclerView.ViewHolder { Holder(View v){super(v);} }
        private List<DownloadEngine.Item> data = new ArrayList<DownloadEngine.Item>();

        void refresh() {
            data = engine.items();
            emptyView.setVisibility(data.isEmpty() ? View.VISIBLE : View.GONE);
            notifyDataSetChanged();
        }

        @Override public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
            android.widget.FrameLayout f = new android.widget.FrameLayout(DownloadsActivity.this);
            f.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new Holder(f);
        }
        @Override public void onBindViewHolder(Holder holder, int position) {
            android.widget.FrameLayout f = (android.widget.FrameLayout) holder.itemView;
            f.removeAllViews();
            f.addView(buildRow(data.get(position)));
        }
        @Override public int getItemCount() { return data.size(); }
        private View buildRow(final DownloadEngine.Item item) {

            LinearLayout row = new LinearLayout(DownloadsActivity.this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackgroundColor(COLOR_CARD);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));

            TextView name = new TextView(DownloadsActivity.this);
            name.setText(item.fileName);
            name.setTextColor(COLOR_TEXT);
            name.setTextSize(16);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setMaxLines(2);
            row.addView(name);

            StringBuilder status = new StringBuilder();
            status.append(item.status).append(" - ")
                    .append(DownloadEngine.progressText(item));
            if (DownloadEngine.STATUS_DOWNLOADING.equals(item.status)) {
                if (item.speedBps > 0) {
                    status.append(" - ").append(DownloadEngine.formatSpeed(item.speedBps));
                }
                if (item.etaSeconds() >= 0) {
                    status.append(" - ETA ")
                            .append(DownloadEngine.formatEta(item.etaSeconds()));
                }
                if (item.chunkStart.length > 1) {
                    status.append(" - ").append(item.chunkStart.length)
                            .append(" connections");
                }
            }
            if (DownloadEngine.STATUS_FAILED.equals(item.status)
                    && item.error != null) {
                status.append("\n").append(item.error);
            }
            TextView detail = new TextView(DownloadsActivity.this);
            detail.setText(status.toString());
            detail.setTextColor(COLOR_MUTED);
            detail.setTextSize(13);
            detail.setPadding(0, dp(4), 0, dp(8));
            row.addView(detail);

            ProgressBar bar = new ProgressBar(DownloadsActivity.this, null,
                    android.R.attr.progressBarStyleHorizontal);
            int pct = item.percent();
            if (pct >= 0) {
                bar.setIndeterminate(false);
                bar.setMax(100);
                bar.setProgress(pct);
            } else {
                bar.setIndeterminate(
                        DownloadEngine.STATUS_DOWNLOADING.equals(item.status));
                bar.setMax(100);
                bar.setProgress(0);
            }
            row.addView(bar, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(6)));

            LinearLayout actions = new LinearLayout(DownloadsActivity.this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.END);
            actions.setPadding(0, dp(6), 0, 0);

            if (DownloadEngine.STATUS_DOWNLOADING.equals(item.status)
                    || DownloadEngine.STATUS_QUEUED.equals(item.status)) {
                Button pause = makeButton("Pause");
                pause.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        engine.pause(item);
                        refresh();
                    }
                });
                actions.addView(pause);
            }
            if (DownloadEngine.STATUS_PAUSED.equals(item.status)
                    || DownloadEngine.STATUS_FAILED.equals(item.status)) {
                Button resume = makeButton("Resume");
                resume.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        engine.resume(item);
                        refresh();
                    }
                });
                actions.addView(resume);
            }
            if (DownloadEngine.STATUS_COMPLETE.equals(item.status)) {
                Button open = makeButton("Open");
                open.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openItem(item);
                    }
                });
                actions.addView(open);
            }
            Button delete = makeButton("Delete");
            delete.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDelete(item);
                }
            });
            actions.addView(delete);
            row.addView(actions);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (DownloadEngine.STATUS_COMPLETE.equals(item.status)) {
                        openItem(item);
                    }
                }
            });
            return row;
        }
    }
}
