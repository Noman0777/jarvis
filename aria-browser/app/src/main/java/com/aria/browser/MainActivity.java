package com.aria.browser;

import android.Manifest;
import androidx.appcompat.app.AppCompatActivity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.DownloadListener;
import android.webkit.GeolocationPermissions;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Method;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * ARIA Browser main screen: UC-Browser-style layout built entirely with
 * framework views (no layouts, no AndroidX).
 *
 * Top address bar + thin progress, native home page with speed dial,
 * bottom bar (Back / Forward / Home / Tabs / Menu), multiple WebView tabs
 * (including incognito), ad + popup blocking, bookmarks/history, find in
 * page, desktop/night mode, file upload, fullscreen video and downloads
 * through {@link DownloadEngine}.
 */
public class MainActivity extends AppCompatActivity {

    private static final int COLOR_BG = Color.parseColor("#F4F5F7");
    private static final int COLOR_BAR = Color.parseColor("#FFFFFF");
    private static final int COLOR_CARD = Color.parseColor("#EEF0F3");
    private static final int COLOR_ACCENT = Color.parseColor("#FF7A00");
    private static final int COLOR_BLUE = Color.parseColor("#1E88E5");
    private static final int COLOR_TEXT = Color.parseColor("#222222");
    private static final int COLOR_MUTED = Color.parseColor("#8A8F98");

    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private static final int REQUEST_FILE_CHOOSER = 1001;
    private static final int REQUEST_NOTIFICATIONS = 1002;

    private static final String PREF_ADBLOCK = "adblock";
    private static final String PREF_BLOCK_POPUPS = "block_popups";
    private static final String PREF_DESKTOP = "desktop_mode";
    private static final String PREF_NIGHT = "night_mode";

    private static final String[] DIAL_NAMES = {
            "Google", "YouTube", "Facebook", "WhatsApp Web",
            "X", "Wikipedia", "GitHub", "Daraz"
    };
    private static final String[] DIAL_URLS = {
            "https://www.google.com",
            "https://www.youtube.com",
            "https://www.facebook.com",
            "https://web.whatsapp.com",
            "https://x.com",
            "https://www.wikipedia.org",
            "https://github.com",
            "https://www.daraz.pk"
    };
    private static final String[] DIAL_COLORS = {
            "#1E88E5", "#E62117", "#1877F2", "#25D366",
            "#222222", "#5A5A5A", "#333333", "#F85606"
    };

    private static final class Tab {
        WebView webView;
        boolean incognito;
        boolean isHome = true;
        boolean loading = false;
        String title = "Home";
        String url = "";
        String errorUrl;
        String detectedVideoUrl;
        String detectedVideoPoster;
    }

    private Store store;
    private final List<Tab> tabs = new ArrayList<Tab>();
    private Tab current;

    private FrameLayout webContainer;
    private View homeView;
    private View errorView;
    private TextView errorText;
    private EditText addressBar;
    private TextView lockIcon;
    private Button reloadButton;
    private ProgressBar progressBar;
    private Button backButton;
    private Button forwardButton;
    private Button tabsButton;
    private LinearLayout findBar;
    private EditText findInput;
    private TextView findCount;

    private Button playerButton;
    private final android.os.Handler videoScanHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable videoScanRunnable = new Runnable() {
        @Override
        public void run() {
            if (current != null && !current.isHome) {
                injectVideoDetector(current);
            }
            videoScanHandler.postDelayed(this, 3000);
        }
    };

    private ValueCallback<Uri[]> fileChooserCallback;
    private View fullscreenView;
    private WebChromeClient.CustomViewCallback fullscreenCallback;

    // ---- lifecycle ------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new Store(this);
        AdBlocker.init(this);
        buildUi();
        requestNotificationPermission();

        Tab tab = createTab(false);
        switchToTab(tab);
        videoScanHandler.postDelayed(videoScanRunnable, 3000);

        Intent intent = getIntent();
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null) {
            navigate(tab, intent.getData().toString());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null && current != null) {
            navigate(current, intent.getData().toString());
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        for (int i = 0; i < tabs.size(); i++) {
            tabs.get(i).webView.onPause();
        }
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onResume() {
        super.onResume();
        for (int i = 0; i < tabs.size(); i++) {
            tabs.get(i).webView.onResume();
        }
    }

    @Override
    protected void onDestroy() {
        videoScanHandler.removeCallbacks(videoScanRunnable);
        for (int i = 0; i < tabs.size(); i++) {
            WebView webView = tabs.get(i).webView;
            webContainer.removeView(webView);
            webView.destroy();
        }
        tabs.clear();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (fullscreenView != null) {
            hideFullscreen();
            return;
        }
        if (findBar.getVisibility() == View.VISIBLE) {
            closeFindBar();
            return;
        }
        if (current == null) {
            super.onBackPressed();
            return;
        }
        if (!current.isHome && current.webView.canGoBack()) {
            current.webView.goBack();
            return;
        }
        if (!current.isHome) {
            showHome(current);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_FILE_CHOOSER && fileChooserCallback != null) {
            Uri[] result = WebChromeClient.FileChooserParams.parseResult(
                    resultCode, data);
            fileChooserCallback.onReceiveValue(result);
            fileChooserCallback = null;
        }
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
        }
    }

    // ---- UI construction --------------------------------------------------

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);

        root.addView(buildTopBar());

        progressBar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        progressBar.setProgressTintList(ColorStateList.valueOf(COLOR_ACCENT));
        progressBar.setProgressBackgroundTintList(
                ColorStateList.valueOf(COLOR_BAR));
        progressBar.setVisibility(View.INVISIBLE);
        root.addView(progressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        FrameLayout stage = new FrameLayout(this);
        webContainer = new FrameLayout(this);
        stage.addView(webContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        homeView = buildHomeView();
        stage.addView(homeView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        errorView = buildErrorView();
        errorView.setVisibility(View.GONE);
        stage.addView(errorView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        playerButton = new Button(this);
        playerButton.setText("\u25B6 ARIA Player");
        playerButton.setTextColor(Color.WHITE);
        playerButton.setAllCaps(false);
        playerButton.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable playerBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{COLOR_ACCENT, COLOR_BLUE});
        playerBg.setCornerRadius(dp(24));
        playerButton.setBackground(playerBg);
        playerButton.setPadding(dp(20), dp(10), dp(20), dp(10));
        playerButton.setVisibility(View.GONE);
        playerButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (current != null && current.detectedVideoUrl != null) {
                    openPlayer(current);
                }
            }
        });
        FrameLayout.LayoutParams playerParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        playerParams.gravity = Gravity.BOTTOM | Gravity.END;
        playerParams.rightMargin = dp(16);
        playerParams.bottomMargin = dp(16);
        stage.addView(playerButton, playerParams);
        root.addView(stage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        findBar = buildFindBar();
        findBar.setVisibility(View.GONE);
        root.addView(findBar);

        root.addView(buildBottomBar());
        setContentView(root);
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(COLOR_BAR);
        bar.setPadding(dp(10), dp(8), dp(6), dp(8));

        lockIcon = new TextView(this);
        lockIcon.setText("\u2302");
        lockIcon.setTextColor(COLOR_ACCENT);
        lockIcon.setTextSize(16);
        lockIcon.setPadding(0, 0, dp(8), 0);
        bar.addView(lockIcon);

        addressBar = new EditText(this);
        addressBar.setHint("Search or Enter URL");
        addressBar.setHintTextColor(COLOR_MUTED);
        addressBar.setTextColor(COLOR_TEXT);
        addressBar.setTextSize(15);
        addressBar.setSingleLine(true);
        addressBar.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        addressBar.setImeOptions(EditorInfo.IME_ACTION_GO);
        addressBar.setSelectAllOnFocus(true);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(COLOR_CARD);
        pill.setCornerRadius(dp(20));
        addressBar.setBackground(pill);
        addressBar.setPadding(dp(14), dp(8), dp(14), dp(8));
        addressBar.setOnEditorActionListener(
                new TextView.OnEditorActionListener() {
                    @Override
                    public boolean onEditorAction(TextView v, int actionId,
                                                  KeyEvent event) {
                        if (actionId == EditorInfo.IME_ACTION_GO
                                || actionId == EditorInfo.IME_ACTION_SEARCH
                                || actionId == EditorInfo.IME_ACTION_DONE) {
                            submitAddress();
                            return true;
                        }
                        return false;
                    }
                });
        bar.addView(addressBar, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        reloadButton = makeBarButton("\u21BB");
        reloadButton.setTextSize(20);
        reloadButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (current == null || current.isHome) {
                    return;
                }
                if (current.loading) {
                    current.webView.stopLoading();
                } else {
                    current.webView.reload();
                }
            }
        });
        bar.addView(reloadButton);
        return bar;
    }

    private View buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(COLOR_BAR);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));

        backButton = makeBottomButton("\u25C0\nBack");
        backButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onBackPressed();
            }
        });
        forwardButton = makeBottomButton("\u25B6\nForward");
        forwardButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (current != null && current.webView.canGoForward()) {
                    current.isHome = false;
                    current.webView.goForward();
                    updateChrome(true);
                }
            }
        });
        Button homeButton = makeBottomButton("\u2302\nHome");
        homeButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (current != null) {
                    showHome(current);
                }
            }
        });
        tabsButton = makeBottomButton("\u25A6\nTabs");
        tabsButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTabsDialog();
            }
        });
        Button menuButton = makeBottomButton("\u2630\nMenu");
        menuButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMenu();
            }
        });

        LinearLayout.LayoutParams each = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(backButton, each);
        bar.addView(forwardButton, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(menuButton, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(tabsButton, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(homeButton, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return bar;
    }

    private Button makeBarButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(COLOR_TEXT);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setAllCaps(false);
        button.setMinWidth(dp(44));
        button.setMinimumWidth(dp(44));
        return button;
    }

    private Button makeBottomButton(String text) {
        Button button = makeBarButton(text);
        button.setTextSize(11);
        button.setGravity(Gravity.CENTER);
        button.setPadding(0, dp(4), 0, dp(4));
        return button;
    }

    private View buildHomeView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(COLOR_BG);
        scroll.setFillViewport(true);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setPadding(dp(20), dp(44), dp(20), dp(32));
        scroll.addView(column, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView logo = new TextView(this);
        logo.setText("A");
        logo.setTextColor(Color.WHITE);
        logo.setTextSize(34);
        logo.setTypeface(Typeface.DEFAULT_BOLD);
        logo.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{COLOR_ACCENT, COLOR_BLUE});
        circle.setShape(GradientDrawable.OVAL);
        logo.setBackground(circle);
        column.addView(logo, new LinearLayout.LayoutParams(dp(76), dp(76)));

        TextView title = new TextView(this);
        title.setText("ARIA Browser");
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(30);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(16), 0, dp(4));
        column.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Search or Enter URL");
        subtitle.setTextColor(COLOR_MUTED);
        subtitle.setTextSize(15);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, 0, 0, dp(28));
        column.addView(subtitle);

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText homeSearch = new EditText(this);
        homeSearch.setHint("Search or Enter URL");
        homeSearch.setHintTextColor(COLOR_MUTED);
        homeSearch.setTextColor(COLOR_TEXT);
        homeSearch.setTextSize(16);
        homeSearch.setSingleLine(true);
        homeSearch.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        homeSearch.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(COLOR_CARD);
        pill.setCornerRadius(dp(26));
        homeSearch.setBackground(pill);
        homeSearch.setPadding(dp(18), dp(13), dp(18), dp(13));
        homeSearch.setOnEditorActionListener(
                new TextView.OnEditorActionListener() {
                    @Override
                    public boolean onEditorAction(TextView v, int actionId,
                                                  KeyEvent event) {
                        String query = homeSearch.getText().toString();
                        homeSearch.setText("");
                        hideKeyboard(homeSearch);
                        loadInput(query);
                        return true;
                    }
                });
        searchRow.addView(homeSearch, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button go = new Button(this);
        go.setText("Go");
        go.setTextColor(Color.WHITE);
        go.setAllCaps(false);
        go.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable goBg = new GradientDrawable();
        goBg.setColor(COLOR_ACCENT);
        goBg.setCornerRadius(dp(26));
        go.setBackground(goBg);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String query = homeSearch.getText().toString();
                homeSearch.setText("");
                hideKeyboard(homeSearch);
                loadInput(query);
            }
        });
        LinearLayout.LayoutParams goParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        goParams.leftMargin = dp(10);
        searchRow.addView(go, goParams);
        column.addView(searchRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(4);
        grid.setPadding(0, dp(34), 0, dp(10));
        for (int i = 0; i < DIAL_NAMES.length; i++) {
            final int index = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(dp(4), dp(10), dp(4), dp(10));
            cell.setClickable(true);
            cell.setFocusable(true);

            TextView icon = new TextView(this);
            icon.setText(DIAL_NAMES[i].substring(0, 1));
            icon.setTextColor(Color.WHITE);
            icon.setTextSize(22);
            icon.setTypeface(Typeface.DEFAULT_BOLD);
            icon.setGravity(Gravity.CENTER);
            GradientDrawable iconBg = new GradientDrawable();
            iconBg.setShape(GradientDrawable.OVAL);
            iconBg.setColor(Color.parseColor(DIAL_COLORS[i]));
            icon.setBackground(iconBg);
            cell.addView(icon, new LinearLayout.LayoutParams(dp(56), dp(56)));

            TextView label = new TextView(this);
            label.setText(DIAL_NAMES[i]);
            label.setTextColor(COLOR_TEXT);
            label.setTextSize(12);
            label.setGravity(Gravity.CENTER);
            label.setMaxLines(1);
            label.setPadding(0, dp(6), 0, 0);
            cell.addView(label);

            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (current != null) {
                        navigate(current, DIAL_URLS[index]);
                    }
                }
            });
            GridLayout.LayoutParams cellParams = new GridLayout.LayoutParams(
                    GridLayout.spec(i / 4), GridLayout.spec(i % 4, 1f));
            cellParams.width = 0;
            cellParams.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            grid.addView(cell, cellParams);
        }
        column.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tip = new TextView(this);
        tip.setText("Ad blocking and popup blocking are on.\n"
                + "Long-press a link to download it at full speed.");
        tip.setTextColor(COLOR_MUTED);
        tip.setTextSize(13);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(0, dp(18), 0, 0);
        column.addView(tip);

        return scroll;
    }

    private View buildErrorView() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER);
        column.setBackgroundColor(COLOR_BG);
        column.setPadding(dp(32), dp(32), dp(32), dp(32));

        TextView heading = new TextView(this);
        heading.setText("Page could not load");
        heading.setTextColor(COLOR_TEXT);
        heading.setTextSize(22);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setGravity(Gravity.CENTER);
        column.addView(heading);

        errorText = new TextView(this);
        errorText.setTextColor(COLOR_MUTED);
        errorText.setTextSize(14);
        errorText.setGravity(Gravity.CENTER);
        errorText.setPadding(0, dp(12), 0, dp(24));
        column.addView(errorText);

        Button retry = new Button(this);
        retry.setText("Retry");
        retry.setTextColor(Color.WHITE);
        retry.setAllCaps(false);
        retry.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_ACCENT);
        bg.setCornerRadius(dp(24));
        retry.setBackground(bg);
        retry.setPadding(dp(36), dp(10), dp(36), dp(10));
        retry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (current == null) {
                    return;
                }
                errorView.setVisibility(View.GONE);
                String target = current.errorUrl != null
                        ? current.errorUrl : current.url;
                if (target != null && target.length() > 0) {
                    navigate(current, target);
                } else {
                    showHome(current);
                }
            }
        });
        column.addView(retry);
        return column;
    }

    private LinearLayout buildFindBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(COLOR_BAR);
        bar.setPadding(dp(10), dp(6), dp(6), dp(6));

        findInput = new EditText(this);
        findInput.setHint("Find in page");
        findInput.setHintTextColor(COLOR_MUTED);
        findInput.setTextColor(COLOR_TEXT);
        findInput.setSingleLine(true);
        findInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(COLOR_CARD);
        pill.setCornerRadius(dp(18));
        findInput.setBackground(pill);
        findInput.setPadding(dp(14), dp(7), dp(14), dp(7));
        findInput.setOnEditorActionListener(
                new TextView.OnEditorActionListener() {
                    @Override
                    public boolean onEditorAction(TextView v, int actionId,
                                                  KeyEvent event) {
                        runFind();
                        return true;
                    }
                });
        bar.addView(findInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        findCount = new TextView(this);
        findCount.setTextColor(COLOR_MUTED);
        findCount.setTextSize(13);
        findCount.setPadding(dp(8), 0, dp(2), 0);
        bar.addView(findCount);

        Button prev = makeBarButton("\u25B2");
        prev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (current != null) {
                    current.webView.findNext(false);
                }
            }
        });
        bar.addView(prev);

        Button next = makeBarButton("\u25BC");
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (current != null) {
                    current.webView.findNext(true);
                }
            }
        });
        bar.addView(next);

        Button close = makeBarButton("\u2715");
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeFindBar();
            }
        });
        bar.addView(close);
        return bar;
    }

    // ---- tabs -------------------------------------------------------------

    private Tab createTab(boolean incognito) {
        final Tab tab = new Tab();
        tab.incognito = incognito;
        tab.title = incognito ? "Incognito" : "Home";

        WebView webView = new WebView(this);
        tab.webView = webView;
        webView.setBackgroundColor(COLOR_BG);
        applyWebSettings(webView);
        webView.addJavascriptInterface(new VideoBridge(tab), "ARIAVideo");
        webView.setWebViewClient(new AriaWebViewClient(tab));
        webView.setWebChromeClient(new AriaWebChromeClient(tab));
        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent,
                                        String contentDisposition,
                                        String mimeType, long contentLength) {
                startDownload(url, userAgent, contentDisposition, mimeType);
            }
        });
        webView.setFindListener(new WebView.FindListener() {
            @Override
            public void onFindResultReceived(int activeMatchOrdinal,
                                             int numberOfMatches,
                                             boolean isDoneCounting) {
                if (tab == current && findCount != null) {
                    if (numberOfMatches == 0) {
                        findCount.setText("0/0");
                    } else {
                        findCount.setText((activeMatchOrdinal + 1)
                                + "/" + numberOfMatches);
                    }
                }
            }
        });
        webView.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                return onWebViewLongClick(tab);
            }
        });

        webView.setVisibility(View.GONE);
        webContainer.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        tabs.add(tab);
        return tab;
    }

    private void switchToTab(Tab tab) {
        current = tab;
        for (int i = 0; i < tabs.size(); i++) {
            tabs.get(i).webView.setVisibility(
                    tabs.get(i) == tab ? View.VISIBLE : View.GONE);
        }
        errorView.setVisibility(View.GONE);
        updatePlayerButton();
        updateChrome(true);
    }

    private void closeTab(Tab tab) {
        int index = tabs.indexOf(tab);
        tabs.remove(tab);
        webContainer.removeView(tab.webView);
        tab.webView.stopLoading();
        tab.webView.destroy();
        if (tabs.isEmpty()) {
            switchToTab(createTab(false));
        } else if (current == tab) {
            int next = Math.min(index, tabs.size() - 1);
            switchToTab(tabs.get(next));
        } else {
            updateChrome(true);
        }
    }

    private void showHome(Tab tab) {
        tab.isHome = true;
        tab.title = tab.incognito ? "Incognito" : "Home";
        if (tab == current) {
            errorView.setVisibility(View.GONE);
            updateChrome(true);
        }
    }

    private void navigate(Tab tab, String url) {
        if (url == null || url.length() == 0) {
            return;
        }
        tab.isHome = false;
        tab.url = url;
        tab.errorUrl = null;
        if (tab == current) {
            errorView.setVisibility(View.GONE);
            homeView.setVisibility(View.GONE);
        }
        tab.webView.loadUrl(url);
        updateChrome(true);
    }

    private void loadInput(String input) {
        String url = resolveInput(input);
        if (url != null && current != null) {
            navigate(current, url);
        }
    }

    private void submitAddress() {
        String input = addressBar.getText().toString();
        hideKeyboard(addressBar);
        addressBar.clearFocus();
        loadInput(input);
    }

    /** Turns typed text into a URL or a Google search. */
    private String resolveInput(String input) {
        if (input == null) {
            return null;
        }
        String text = input.trim();
        if (text.length() == 0) {
            return null;
        }
        String lower = text.toLowerCase(java.util.Locale.US);
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("about:") || lower.startsWith("data:")) {
            return text;
        }
        boolean looksLikeHost = text.indexOf(' ') < 0
                && (text.indexOf('.') > 0 || lower.startsWith("localhost"));
        if (looksLikeHost) {
            return "https://" + text;
        }
        try {
            return "https://www.google.com/search?q="
                    + URLEncoder.encode(text, "UTF-8");
        } catch (Exception e) {
            return "https://www.google.com/search?q=" + text;
        }
    }

    private void updateChrome(boolean forceAddress) {
        if (current == null) {
            return;
        }
        homeView.setVisibility(current.isHome ? View.VISIBLE : View.GONE);
        tabsButton.setText("\u25A6\nTabs (" + tabs.size() + ")");

        if (forceAddress || !addressBar.hasFocus()) {
            addressBar.setText(current.isHome ? "" : current.url);
        }
        if (current.isHome) {
            lockIcon.setText(current.incognito ? "\u25D0" : "\u2302");
            lockIcon.setTextColor(COLOR_ACCENT);
        } else if (current.url.startsWith("https://")) {
            lockIcon.setText("\uD83D\uDD12");
            lockIcon.setTextColor(COLOR_ACCENT);
        } else {
            lockIcon.setText("\u26A0");
            lockIcon.setTextColor(Color.parseColor("#FFB020"));
        }
        reloadButton.setText(current.loading ? "\u2715" : "\u21BB");
        backButton.setAlpha(
                (!current.isHome && current.webView.canGoBack()) ? 1f : 0.45f);
        forwardButton.setAlpha(
                current.webView.canGoForward() ? 1f : 0.45f);
        if (!current.loading) {
            progressBar.setVisibility(View.INVISIBLE);
        }
    }

    private void hideKeyboard(View view) {
        InputMethodManager imm = (InputMethodManager)
                getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    // ---- WebView configuration -------------------------------------------

    private boolean adBlockEnabled() {
        return store.getBool(PREF_ADBLOCK, true);
    }

    private boolean blockPopupsEnabled() {
        return store.getBool(PREF_BLOCK_POPUPS, true);
    }

    private void applyWebSettings(WebView webView) {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setSupportZoom(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setMixedContentMode(
                WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setSafeBrowsingEnabled(true);
        settings.setGeolocationEnabled(true);
        settings.setTextZoom(100);
        settings.setSupportMultipleWindows(!blockPopupsEnabled());
        settings.setJavaScriptCanOpenWindowsAutomatically(
                !blockPopupsEnabled());
        settings.setUserAgentString(store.getBool(PREF_DESKTOP, false)
                ? DESKTOP_UA : null);
        applyNightMode(settings);

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        // Third-party cookies keep logins (Google, Facebook) working;
        // ad/tracker hosts are still cut off by the ad blocker.
        cookies.setAcceptThirdPartyCookies(webView, true);
    }

    private void applyNightMode(WebSettings settings) {
        // WebSettings.setAlgorithmicDarkeningAllowed exists on API 33+.
        // Called reflectively so the same source compiles/runs on API 26+.
        if (Build.VERSION.SDK_INT < 33) {
            return;
        }
        try {
            Method method = WebSettings.class.getMethod(
                    "setAlgorithmicDarkeningAllowed", boolean.class);
            method.invoke(settings,
                    Boolean.valueOf(store.getBool(PREF_NIGHT, false)));
        } catch (Exception ignored) {
            // Older WebView provider: night mode stays UI-only.
        }
    }

    private void refreshAllWebSettings() {
        for (int i = 0; i < tabs.size(); i++) {
            applyWebSettings(tabs.get(i).webView);
        }
    }

    // ---- WebView clients ---------------------------------------------------

    private final class AriaWebViewClient extends WebViewClient {
        private final Tab tab;

        AriaWebViewClient(Tab tab) {
            this.tab = tab;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view,
                                                WebResourceRequest request) {
            String url = request.getUrl() == null
                    ? null : request.getUrl().toString();
            if (adBlockEnabled() && url != null
                    && (url.startsWith("http://") || url.startsWith("https://"))) {
                boolean crossDomain = false;
                try {
                    String cur = android.net.Uri.parse(tab.url).getHost();
                    String nxt = request.getUrl().getHost();
                    crossDomain = cur != null && nxt != null && !cur.equals(nxt);
                } catch (Exception ignored) {}
                if (AdBlocker.isRedirectAd(url)
                        || (crossDomain && !request.hasGesture()
                            && AdBlocker.isAdHost(request.getUrl().getHost()))) {
                    AdBlocker.blockedCount.incrementAndGet();
                    toast("Ad roka gaya");
                    return true;
                }
            }
            return handleExternalScheme(url);
        }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return handleExternalScheme(url);
        }

        private boolean handleExternalScheme(String url) {
            if (url == null) {
                return false;
            }
            String lower = url.toLowerCase(java.util.Locale.US);
            if (lower.startsWith("http://") || lower.startsWith("https://")
                    || lower.startsWith("about:") || lower.startsWith("data:")
                    || lower.startsWith("blob:") || lower.startsWith("file:")) {
                return false;
            }
            // tel:, mailto:, whatsapp:, intent:, market: ... -> other apps
            try {
                Intent intent;
                if (lower.startsWith("intent://")) {
                    intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                    String fallback = intent.getStringExtra(
                            "browser_fallback_url");
                    if (intent.resolveActivity(getPackageManager()) == null
                            && fallback != null) {
                        navigate(tab, fallback);
                        return true;
                    }
                } else {
                    intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                }
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception e) {
                toast("No app can open this link");
            }
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(
                WebView view, WebResourceRequest request) {
            if (adBlockEnabled() && request.getUrl() != null
                    && AdBlocker.isAdUrl(request.getUrl())) {
                return AdBlocker.emptyResponse();
            }
            return null;
        }

        @Override
        public void onPageStarted(WebView view, String url,
                                  android.graphics.Bitmap favicon) {
            tab.loading = true;
            tab.isHome = false;
            tab.url = url == null ? "" : url;
            tab.errorUrl = null;
            tab.detectedVideoUrl = null;
            AdBlocker.pageBlocked.set(0);
            tab.detectedVideoPoster = null;
            if (tab == current) {
                updatePlayerButton();
            }
            if (adBlockEnabled()) {
                view.evaluateJavascript(AdBlocker.CLICK_GUARD_JS, null);
            }
            if (tab == current) {
                homeView.setVisibility(View.GONE);
                errorView.setVisibility(View.GONE);
                progressBar.setVisibility(View.VISIBLE);
                updateChrome(false);
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            tab.loading = false;
            tab.url = url == null ? tab.url : url;
            String title = view.getTitle();
            if (title != null && title.length() > 0) {
                tab.title = title;
            }
            if (!tab.incognito) {
                store.addHistory(tab.title, tab.url);
            }
            if (adBlockEnabled()) {
                view.evaluateJavascript(AdBlocker.cosmeticJs(), null);
                view.evaluateJavascript(AdBlocker.CLICK_GUARD_JS, null);
            }
            injectVideoDetector(tab);
            if (tab == current) {
                progressBar.setVisibility(View.INVISIBLE);
                updateChrome(false);
            }
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String url,
                                           boolean isReload) {
            tab.url = url == null ? tab.url : url;
            if (!tab.incognito && !tab.isHome) {
                String title = view.getTitle();
                store.addHistory(
                        title == null || title.length() == 0 ? tab.title : title,
                        tab.url);
            }
            if (tab == current) {
                updateChrome(false);
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                                    WebResourceError error) {
            if (request.isForMainFrame()) {
                tab.loading = false;
                tab.errorUrl = request.getUrl() == null
                        ? tab.url : request.getUrl().toString();
                if (tab == current) {
                    progressBar.setVisibility(View.INVISIBLE);
                    CharSequence description = error.getDescription();
                    errorText.setText((description == null
                            ? "Check your connection and try again."
                            : description.toString())
                            + "\n\n" + tab.errorUrl);
                    errorView.setVisibility(View.VISIBLE);
                    updateChrome(false);
                }
            }
        }

        @Override
        public void onReceivedSslError(WebView view,
                                       final SslErrorHandler handler,
                                       SslError error) {
            // Never proceed silently: the user decides.
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Security warning")
                    .setMessage("The certificate for this site is not trusted"
                            + " (error " + error.getPrimaryError() + ").\n\n"
                            + error.getUrl()
                            + "\n\nContinue anyway?")
                    .setPositiveButton("Continue",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog,
                                                    int which) {
                                    handler.proceed();
                                }
                            })
                    .setNegativeButton("Go back",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog,
                                                    int which) {
                                    handler.cancel();
                                }
                            })
                    .setOnCancelListener(
                            new DialogInterface.OnCancelListener() {
                                @Override
                                public void onCancel(DialogInterface dialog) {
                                    handler.cancel();
                                }
                            })
                    .show();
        }

        @Override
        public void onFormResubmission(WebView view, android.os.Message dontResend,
                                       android.os.Message resend) {
            dontResend.sendToTarget();
        }
    }

    private final class AriaWebChromeClient extends WebChromeClient {
        private final Tab tab;

        AriaWebChromeClient(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            if (tab == current) {
                progressBar.setProgress(newProgress);
                progressBar.setVisibility(
                        newProgress >= 100 ? View.INVISIBLE : View.VISIBLE);
            }
        }

        @Override
        public void onReceivedTitle(WebView view, String title) {
            if (title != null && title.length() > 0) {
                tab.title = title;
            }
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog,
                                      boolean isUserGesture,
                                      android.os.Message resultMsg) {
            if (blockPopupsEnabled()) {
                AdBlocker.blockedCount.incrementAndGet();
                toast("Ad roka gaya");
                return false;
            }
            Tab newTab = createTab(tab.incognito);
            WebView.WebViewTransport transport =
                    (WebView.WebViewTransport) resultMsg.obj;
            transport.setWebView(newTab.webView);
            resultMsg.sendToTarget();
            newTab.isHome = false;
            switchToTab(newTab);
            return true;
        }

        @Override
        public boolean onShowFileChooser(WebView webView,
                                         ValueCallback<Uri[]> filePathCallback,
                                         FileChooserParams fileChooserParams) {
            if (fileChooserCallback != null) {
                fileChooserCallback.onReceiveValue(null);
            }
            fileChooserCallback = filePathCallback;
            Intent intent = fileChooserParams.createIntent();
            try {
                startActivityForResult(intent, REQUEST_FILE_CHOOSER);
                return true;
            } catch (ActivityNotFoundException e) {
                fileChooserCallback = null;
                toast("No file picker available");
                return false;
            }
        }

        @Override
        public void onGeolocationPermissionsShowPrompt(
                final String origin,
                final GeolocationPermissions.Callback callback) {
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Location request")
                    .setMessage(origin + " wants to use your location.")
                    .setPositiveButton("Allow",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog,
                                                    int which) {
                                    callback.invoke(origin, true, false);
                                }
                            })
                    .setNegativeButton("Block",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog,
                                                    int which) {
                                    callback.invoke(origin, false, false);
                                }
                            })
                    .setOnCancelListener(
                            new DialogInterface.OnCancelListener() {
                                @Override
                                public void onCancel(DialogInterface dialog) {
                                    callback.invoke(origin, false, false);
                                }
                            })
                    .show();
        }

        @Override
        public void onPermissionRequest(final PermissionRequest request) {
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Site permission")
                    .setMessage(request.getOrigin()
                            + " is asking for camera/microphone access.")
                    .setPositiveButton("Allow",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog,
                                                    int which) {
                                    request.grant(request.getResources());
                                }
                            })
                    .setNegativeButton("Block",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog,
                                                    int which) {
                                    request.deny();
                                }
                            })
                    .setOnCancelListener(
                            new DialogInterface.OnCancelListener() {
                                @Override
                                public void onCancel(DialogInterface dialog) {
                                    request.deny();
                                }
                            })
                    .show();
        }

        @Override
        public void onShowCustomView(final View view,
                                     final CustomViewCallback callback) {
            if (fullscreenView != null) {
                callback.onCustomViewHidden();
                return;
            }
            if (tab.detectedVideoUrl != null) {
                // A direct stream is known: offer the MX-style player,
                // with plain WebView fullscreen as the safe fallback
                // (DRM/blob/embedded video must never break).
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Video player")
                        .setMessage("Is video ko ARIA Player (MX style) mein "
                                + "chalayein?")
                        .setPositiveButton("ARIA Player",
                                new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d,
                                                        int which) {
                                        callback.onCustomViewHidden();
                                        openPlayer(tab);
                                    }
                                })
                        .setNegativeButton("Fullscreen yahin",
                                new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d,
                                                        int which) {
                                        showFullscreenView(view, callback);
                                    }
                                })
                        .setOnCancelListener(
                                new DialogInterface.OnCancelListener() {
                                    @Override
                                    public void onCancel(DialogInterface d) {
                                        callback.onCustomViewHidden();
                                    }
                                })
                        .show();
                return;
            }
            showFullscreenView(view, callback);
        }

        private void showFullscreenView(View view,
                                        CustomViewCallback callback) {
            fullscreenView = view;
            fullscreenCallback = callback;
            FrameLayout decor = (FrameLayout) getWindow().getDecorView();
            decor.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            getWindow().addFlags(
                    WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }

        @Override
        public void onHideCustomView() {
            hideFullscreen();
        }

        @Override
        public boolean onJsAlert(WebView view, String url, String message,
                                 final JsResult result) {
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(tab.title)
                    .setMessage(message)
                    .setPositiveButton("OK",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog,
                                                    int which) {
                                    result.confirm();
                                }
                            })
                    .setOnCancelListener(
                            new DialogInterface.OnCancelListener() {
                                @Override
                                public void onCancel(DialogInterface dialog) {
                                    result.cancel();
                                }
                            })
                    .show();
            return true;
        }

        @Override
        public boolean onJsConfirm(WebView view, String url, String message,
                                   final JsResult result) {
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(tab.title)
                    .setMessage(message)
                    .setPositiveButton("OK",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog,
                                                    int which) {
                                    result.confirm();
                                }
                            })
                    .setNegativeButton("Cancel",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog,
                                                    int which) {
                                    result.cancel();
                                }
                            })
                    .setOnCancelListener(
                            new DialogInterface.OnCancelListener() {
                                @Override
                                public void onCancel(DialogInterface dialog) {
                                    result.cancel();
                                }
                            })
                    .show();
            return true;
        }

        @Override
        public boolean onJsPrompt(WebView view, String url, String message,
                                  String defaultValue,
                                  final JsPromptResult result) {
            final EditText input = new EditText(MainActivity.this);
            input.setText(defaultValue == null ? "" : defaultValue);
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(tab.title)
                    .setMessage(message)
                    .setView(input)
                    .setPositiveButton("OK",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog,
                                                    int which) {
                                    result.confirm(
                                            input.getText().toString());
                                }
                            })
                    .setNegativeButton("Cancel",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog,
                                                    int which) {
                                    result.cancel();
                                }
                            })
                    .setOnCancelListener(
                            new DialogInterface.OnCancelListener() {
                                @Override
                                public void onCancel(DialogInterface dialog) {
                                    result.cancel();
                                }
                            })
                    .show();
            return true;
        }
    }

    private void hideFullscreen() {
        if (fullscreenView == null) {
            return;
        }
        FrameLayout decor = (FrameLayout) getWindow().getDecorView();
        decor.removeView(fullscreenView);
        fullscreenView = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (fullscreenCallback != null) {
            fullscreenCallback.onCustomViewHidden();
            fullscreenCallback = null;
        }
    }

    // ---- downloads ---------------------------------------------------------

    private void startDownload(String url, String userAgent,
                               String contentDisposition, String mimeType) {
        if (url == null || url.length() == 0) {
            return;
        }
        String cookie = CookieManager.getInstance().getCookie(url);
        String ua = userAgent;
        if (ua == null && current != null) {
            ua = current.webView.getSettings().getUserAgentString();
        }
        DownloadEngine.Item item = DownloadEngine.get(this).start(
                url, ua, contentDisposition, mimeType, cookie);
        toast("Downloading " + item.fileName);
    }

    private boolean onWebViewLongClick(final Tab tab) {
        WebView.HitTestResult result = tab.webView.getHitTestResult();
        int type = result.getType();
        final String extra = result.getExtra();
        if (extra == null || extra.length() == 0) {
            return false;
        }
        boolean isLink = type == WebView.HitTestResult.SRC_ANCHOR_TYPE
                || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE;
        boolean isImage = type == WebView.HitTestResult.IMAGE_TYPE
                || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE;
        if (!isLink && !isImage) {
            return false;
        }
        String[] options = isImage
                ? new String[]{"Open", "Download", "Copy link"}
                : new String[]{"Open in new tab", "Download link", "Copy link"};
        new AlertDialog.Builder(this)
                .setTitle(extra)
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            Tab newTab = createTab(tab.incognito);
                            switchToTab(newTab);
                            navigate(newTab, extra);
                        } else if (which == 1) {
                            startDownload(extra,
                                    tab.webView.getSettings()
                                            .getUserAgentString(),
                                    null, null);
                        } else {
                            copyToClipboard(extra);
                        }
                    }
                })
                .show();
        return true;
    }

    private void copyToClipboard(String text) {
        ClipboardManager clipboard = (ClipboardManager)
                getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("link", text));
            toast("Link copied");
        }
    }

    // ---- menu ---------------------------------------------------------------

    private String onOff(boolean value) {
        return value ? "ON" : "OFF";
    }

    private void showMenu() {
        final String[] labels = {
            "Bookmark +", "Bookmarks", "History", "Downloads",
            "New tab", "Incognito", "Desktop: " + onOff(store.getBool(PREF_DESKTOP, false)),
            "Night: " + onOff(store.getBool(PREF_NIGHT, false)),
            "Find", "Share", "Copy link",
            "Adblock: " + onOff(adBlockEnabled()),
            "Popups: " + onOff(blockPopupsEnabled()), "Clear data"
        };
        final String[] icons = {"\u2605","\u2630","\u21BA","\u2B07","\uFF0B","\u25D0","\uD83D\uDCBB","\u263E","\uD83D\uDD0D","\u2197","\u2398","\uD83D\uDEE1","\u26D4","\uD83D\uDDD1"};
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.WHITE);
        panel.setPadding(dp(16), dp(14), dp(16), dp(18));
        TextView head = new TextView(this);
        head.setText("Ads blocked: " + AdBlocker.blockedCount.get()
                + "  (is page par " + AdBlocker.pageBlocked.get() + ")");
        head.setTextColor(COLOR_ACCENT);
        head.setTextSize(15);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setGravity(Gravity.CENTER);
        head.setPadding(0, 0, 0, dp(12));
        panel.addView(head);
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(4);
        final AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(dp(2), dp(10), dp(2), dp(10));
            cell.setClickable(true);
            TextView icon = new TextView(this);
            icon.setText(icons[i]);
            icon.setTextSize(22);
            icon.setTextColor(COLOR_BLUE);
            icon.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(Color.parseColor("#FFF1E6"));
            icon.setBackground(bg);
            cell.addView(icon, new LinearLayout.LayoutParams(dp(52), dp(52)));
            TextView label = new TextView(this);
            label.setText(labels[i]);
            label.setTextSize(11);
            label.setTextColor(COLOR_TEXT);
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, dp(5), 0, 0);
            cell.addView(label);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (holder[0] != null) holder[0].dismiss();
                    onMenuItem(index);
                }
            });
            GridLayout.LayoutParams gp = new GridLayout.LayoutParams(
                    GridLayout.spec(i / 4), GridLayout.spec(i % 4, 1f));
            gp.width = 0; gp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            grid.addView(cell, gp);
        }
        panel.addView(grid);
        AlertDialog dialog = new AlertDialog.Builder(this).setView(panel).create();
        holder[0] = dialog;
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setGravity(Gravity.BOTTOM);
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void onMenuItem(int which) {
        switch (which) {
            case 0:
                addBookmarkCurrent();
                break;
            case 1:
                showEntriesDialog(true);
                break;
            case 2:
                showEntriesDialog(false);
                break;
            case 3:
                startActivity(new Intent(this, DownloadsActivity.class));
                break;
            case 4:
                switchToTab(createTab(false));
                break;
            case 5:
                switchToTab(createTab(true));
                toast("Incognito tab: history and bookmarks are not saved. "
                        + "Cookies are shared with normal tabs.");
                break;
            case 6: {
                boolean next = !store.getBool(PREF_DESKTOP, false);
                store.setBool(PREF_DESKTOP, next);
                refreshAllWebSettings();
                if (current != null && !current.isHome) {
                    current.webView.reload();
                }
                toast("Desktop mode " + onOff(next));
                break;
            }
            case 7: {
                boolean next = !store.getBool(PREF_NIGHT, false);
                store.setBool(PREF_NIGHT, next);
                refreshAllWebSettings();
                if (current != null && !current.isHome) {
                    current.webView.reload();
                }
                toast("Night mode " + onOff(next)
                        + (Build.VERSION.SDK_INT < 33
                                ? " (page darkening needs Android 13+)" : ""));
                break;
            }
            case 8:
                openFindBar();
                break;
            case 9:
                shareCurrent();
                break;
            case 10:
                if (current != null && !current.isHome
                        && current.url.length() > 0) {
                    copyToClipboard(current.url);
                } else {
                    toast("Nothing to copy on the home page");
                }
                break;
            case 11: {
                boolean next = !adBlockEnabled();
                store.setBool(PREF_ADBLOCK, next);
                toast("Ad blocker " + onOff(next));
                if (current != null && !current.isHome) {
                    current.webView.reload();
                }
                break;
            }
            case 12: {
                boolean next = !blockPopupsEnabled();
                store.setBool(PREF_BLOCK_POPUPS, next);
                refreshAllWebSettings();
                toast("Popup blocking " + onOff(next));
                break;
            }
            case 13:
                confirmClearData();
                break;
            default:
                break;
        }
    }

    private void addBookmarkCurrent() {
        if (current == null || current.isHome || current.url.length() == 0) {
            toast("Open a page first");
            return;
        }
        if (current.incognito) {
            toast("Bookmarks are not saved in incognito tabs");
            return;
        }
        boolean added = store.addBookmark(current.title, current.url);
        toast(added ? "Bookmark added" : "Already bookmarked");
    }

    private void shareCurrent() {
        if (current == null || current.isHome || current.url.length() == 0) {
            toast("Open a page first");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_SUBJECT, current.title);
        intent.putExtra(Intent.EXTRA_TEXT, current.title + "\n" + current.url);
        startActivity(Intent.createChooser(intent, "Share via"));
    }

    private void confirmClearData() {
        new AlertDialog.Builder(this)
                .setTitle("Clear browsing data?")
                .setMessage("This clears history, cache, cookies and site "
                        + "storage. Bookmarks and downloads are kept. "
                        + "You will be signed out of websites.")
                .setPositiveButton("Clear",
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog,
                                                int which) {
                                clearBrowsingData();
                            }
                        })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void clearBrowsingData() {
        store.clearHistory();
        for (int i = 0; i < tabs.size(); i++) {
            WebView webView = tabs.get(i).webView;
            webView.clearCache(true);
            webView.clearHistory();
            webView.clearFormData();
        }
        CookieManager.getInstance().removeAllCookies(null);
        CookieManager.getInstance().flush();
        WebStorage.getInstance().deleteAllData();
        toast("Browsing data cleared");
    }

    // ---- bookmarks / history ------------------------------------------------

    private void showEntriesDialog(final boolean bookmarks) {
        final List<Store.Entry> entries =
                bookmarks ? store.bookmarks() : store.history();
        if (entries.isEmpty()) {
            toast(bookmarks ? "No bookmarks yet" : "No history yet");
            return;
        }
        List<String> rows = new ArrayList<String>();
        for (int i = 0; i < entries.size(); i++) {
            Store.Entry entry = entries.get(i);
            String title = entry.title.length() > 0 ? entry.title : entry.url;
            rows.add(title + "\n" + entry.url);
        }
        final ListView listView = new ListView(this);
        listView.setAdapter(new ArrayAdapter<String>(
                this, android.R.layout.simple_list_item_1, rows));

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(bookmarks ? "Bookmarks" : "History")
                .setView(listView)
                .setNegativeButton("Close", null);
        if (!bookmarks) {
            builder.setNeutralButton("Clear history",
                    new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            store.clearHistory();
                            toast("History cleared");
                        }
                    });
        }
        final AlertDialog dialog = builder.create();

        listView.setOnItemClickListener(
                new android.widget.AdapterView.OnItemClickListener() {
                    @Override
                    public void onItemClick(android.widget.AdapterView<?> parent,
                                            View view, int position, long id) {
                        dialog.dismiss();
                        if (current != null) {
                            navigate(current, entries.get(position).url);
                        }
                    }
                });
        listView.setOnItemLongClickListener(
                new android.widget.AdapterView.OnItemLongClickListener() {
                    @Override
                    public boolean onItemLongClick(
                            android.widget.AdapterView<?> parent, View view,
                            final int position, long id) {
                        final Store.Entry entry = entries.get(position);
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle(bookmarks
                                        ? "Delete bookmark?" : "Delete entry?")
                                .setMessage(entry.url)
                                .setPositiveButton("Delete",
                                        new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(
                                                    DialogInterface d, int w) {
                                                if (bookmarks) {
                                                    store.removeBookmark(entry.url);
                                                } else {
                                                    store.removeHistory(entry.url);
                                                }
                                                dialog.dismiss();
                                                showEntriesDialog(bookmarks);
                                            }
                                        })
                                .setNegativeButton("Cancel", null)
                                .show();
                        return true;
                    }
                });
        dialog.show();
    }

    // ---- tabs dialog ----------------------------------------------------------

    private void showTabsDialog() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Tabs (" + tabs.size() + ")")
                .setView(scroll)
                .setPositiveButton("New tab",
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                switchToTab(createTab(false));
                            }
                        })
                .setNeutralButton("Incognito",
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                switchToTab(createTab(true));
                                toast("Incognito tab: history and bookmarks "
                                        + "are not saved.");
                            }
                        })
                .setNegativeButton("Close", null)
                .create();

        for (int i = 0; i < tabs.size(); i++) {
            final Tab tab = tabs.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(10), dp(8), dp(10));
            if (tab == current) {
                row.setBackgroundColor(COLOR_CARD);
            }

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(this);
            title.setText((tab.incognito ? "\u25D0 " : "") + tab.title);
            title.setTextColor(COLOR_TEXT);
            title.setTextSize(15);
            title.setMaxLines(1);
            texts.addView(title);
            TextView url = new TextView(this);
            url.setText(tab.isHome ? "Home" : tab.url);
            url.setTextColor(COLOR_MUTED);
            url.setTextSize(12);
            url.setMaxLines(1);
            texts.addView(url);
            row.addView(texts, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button close = makeBarButton("\u2715");
            close.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    closeTab(tab);
                    showTabsDialog();
                }
            });
            row.addView(close);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    switchToTab(tab);
                }
            });
            column.addView(row);
        }
        dialog.show();
    }

    // ---- find in page ---------------------------------------------------------

    private void openFindBar() {
        if (current == null || current.isHome) {
            toast("Open a page first");
            return;
        }
        findBar.setVisibility(View.VISIBLE);
        findCount.setText("");
        findInput.requestFocus();
        InputMethodManager imm = (InputMethodManager)
                getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void runFind() {
        if (current == null) {
            return;
        }
        String query = findInput.getText().toString().trim();
        if (query.length() == 0) {
            current.webView.clearMatches();
            findCount.setText("");
            return;
        }
        current.webView.findAllAsync(query);
        hideKeyboard(findInput);
    }

    private void closeFindBar() {
        findBar.setVisibility(View.GONE);
        if (current != null) {
            current.webView.clearMatches();
        }
        hideKeyboard(findInput);
    }

    // ---- ARIA Player (MX style) integration --------------------------------

    /**
     * The only bridge exposed to web pages. It can do exactly one thing:
     * report a detected direct video URL. Playback only starts when the
     * user taps the floating ARIA Player button.
     */
    private final class VideoBridge {
        private final Tab tab;

        VideoBridge(Tab tab) {
            this.tab = tab;
        }

        @JavascriptInterface
        public void videoDetected(final String url, final String poster,
                                  final String title) {
            if (url == null) {
                return;
            }
            final String trimmed = url.trim();
            String lower = trimmed.toLowerCase(java.util.Locale.US);
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                return; // blob:/data:/MSE streams stay in the WebView
            }
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    tab.detectedVideoUrl = trimmed;
                    tab.detectedVideoPoster = poster;
                    if (tab == current) {
                        updatePlayerButton();
                    }
                }
            });
        }
    }

    private void updatePlayerButton() {
        if (playerButton == null) {
            return;
        }
        boolean show = current != null && !current.isHome
                && current.detectedVideoUrl != null;
        playerButton.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void injectVideoDetector(Tab tab) {
        if (tab == null || tab.isHome) {
            return;
        }
        tab.webView.evaluateJavascript(VIDEO_DETECTOR_JS, null);
    }

    private void openPlayer(Tab tab) {
        if (tab.detectedVideoUrl == null) {
            return;
        }
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra(PlayerActivity.EXTRA_URL, tab.detectedVideoUrl);
        intent.putExtra(PlayerActivity.EXTRA_TITLE,
                tab.title == null || tab.title.length() == 0
                        ? "Video" : tab.title);
        intent.putExtra(PlayerActivity.EXTRA_USER_AGENT,
                tab.webView.getSettings().getUserAgentString());
        intent.putExtra(PlayerActivity.EXTRA_COOKIE,
                CookieManager.getInstance().getCookie(tab.detectedVideoUrl));
        intent.putExtra(PlayerActivity.EXTRA_REFERER, tab.url);
        startActivity(intent);
    }

    /**
     * Watches for <video> elements (including ones added later), play
     * events and fullscreen changes, and reports direct stream URLs.
     * Re-injected periodically; the guard flag makes repeat runs cheap
     * while still rescanning for new elements.
     */
    private static final String VIDEO_DETECTOR_JS =
            "(function(){try{"
            + "function report(v){try{"
            + "var src=v.currentSrc||v.src||'';"
            + "if(!src){var s=v.querySelector('source');"
            + "if(s)src=s.src||'';}"
            + "if(src&&src.indexOf('blob:')!==0&&src.indexOf('data:')!==0){"
            + "window.ARIAVideo.videoDetected(src,v.poster||'',"
            + "document.title||'');}"
            + "}catch(e){}}"
            + "function scan(){var vs=document.querySelectorAll('video');"
            + "for(var i=0;i<vs.length;i++){var v=vs[i];"
            + "if(!v.__ariaHooked){v.__ariaHooked=true;"
            + "v.addEventListener('play',function(){report(this);});"
            + "v.addEventListener('loadedmetadata',function(){report(this);});"
            + "v.addEventListener('canplay',function(){report(this);});}"
            + "if(v.currentSrc||v.src)report(v);}}"
            + "scan();"
            + "if(!window.__ariaVideoHooked){window.__ariaVideoHooked=true;"
            + "document.addEventListener('fullscreenchange',function(){scan();});"
            + "if(window.MutationObserver){"
            + "new MutationObserver(function(){scan();})"
            + ".observe(document.documentElement,"
            + "{childList:true,subtree:true});}"
            + "setInterval(scan,4000);}"
            + "}catch(e){}})();";
}
