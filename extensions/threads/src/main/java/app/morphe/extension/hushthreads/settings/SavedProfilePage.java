/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.settings;

import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.AndroidRuntimeException;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toolbar;

import app.morphe.extension.shared.L10n;

/** The public website, opened only on a tap. Back closes this window, not the saved thread beneath it. */
final class SavedProfilePage extends Dialog implements View.OnAttachStateChangeListener {
    private static final int FILL = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private final View owner;
    private final Uri address;
    private final FrameLayout body;
    private final ProgressBar progress;
    private final LinearLayout failure;
    private WebView web;

    static void open(View anchor, String handle) {
        new SavedProfilePage(anchor, handle).show();
    }

    private SavedProfilePage(View anchor, String handle) {
        super(anchor.getContext(), ScreenColors.THEME);
        owner = anchor.getRootView();
        address = Uri.parse("https://www.threads.com/" + handle);
        Context context = getContext();
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout page = new LinearLayout(context);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        page.setBackgroundColor(ScreenColors.DEFAULT.background);
        Toolbar bar = new Toolbar(context);
        TypedValue back = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.homeAsUpIndicator, back, true);
        bar.setNavigationIcon(back.resourceId);
        bar.setNavigationContentDescription(L10n.t(context, "Back"));
        bar.setNavigationOnClickListener(v -> dismiss());
        bar.setTitle(handle);
        bar.setTitleTextColor(ScreenColors.DEFAULT.title);
        page.addView(bar, FILL, WRAP);
        body = new FrameLayout(context);
        page.addView(body, FILL, FILL);
        progress = new ProgressBar(context);
        body.addView(progress, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));
        failure = new LinearLayout(context);
        failure.setOrientation(LinearLayout.VERTICAL);
        failure.setGravity(Gravity.CENTER);
        TextView error = new TextView(context);
        error.setText(L10n.t(context, "Couldn't load this public profile."));
        error.setTextColor(ScreenColors.DEFAULT.title);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        failure.addView(error);
        Button retry = new Button(context);
        retry.setText(L10n.t(context, "Retry"));
        retry.setOnClickListener(v -> load());
        failure.addView(retry);
        body.addView(failure, FILL, FILL);
        setContentView(page);
        getWindow().setLayout(FILL, FILL);
    }

    @Override public void show() {
        super.show();
        owner.addOnAttachStateChangeListener(this);
        load();
    }

    @Override public void dismiss() {
        owner.removeOnAttachStateChangeListener(this);
        releaseWeb();
        super.dismiss();
    }

    @Override public void onViewAttachedToWindow(View view) { }
    @Override public void onViewDetachedFromWindow(View view) { dismiss(); }

    private void releaseWeb() {
        if (web == null) return;
        WebView old = web;
        web = null;
        body.removeView(old);
        old.destroy();
    }

    private void failed() {
        progress.setVisibility(View.GONE);
        if (web != null) web.setVisibility(View.GONE);
        failure.setVisibility(View.VISIBLE);
    }

    @SuppressLint("SetJavaScriptEnabled") // Threads renders the profile via its own scripts. No native bridge.
    private void load() {
        if (web == null) {
            try {
                web = new WebView(getContext());
            } catch (AndroidRuntimeException noProvider) {
                failed();
                return;
            }
            WebSettings settings = web.getSettings();
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
            settings.setSupportMultipleWindows(true); // With no WebChromeClient, new windows are denied.
            settings.setJavaScriptEnabled(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
            web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            web.setWebViewClient(new Client());
            body.addView(web, 0, new FrameLayout.LayoutParams(FILL, FILL));
        }
        failure.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
        web.setVisibility(View.VISIBLE);
        web.loadUrl(address.toString());
    }

    boolean accepts(Uri uri) {
        if (!"https".equals(uri.getScheme()) || !address.getEncodedAuthority().equals(uri.getEncodedAuthority())) return false;
        // Threads rewrites its own page with tracking parameters, fragments and sometimes an encoded @.
        String path = uri.getPath();
        return address.getPath().equals(path) || (address.getPath() + "/").equals(path);
    }

    private final class Client extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            boolean blocked = !request.isForMainFrame() || !"GET".equals(request.getMethod()) || !accepts(request.getUrl());
            // Silently ignore the website's attempt to hand the already visible page to the native app.
            if (blocked && request.isForMainFrame() && request.isRedirect()
                    && "https".equals(request.getUrl().getScheme())) failed();
            return blocked;
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            // POST navigations don't call shouldOverrideUrlLoading. No login, submission or
            // external destination may become this window's top-level document.
            if (!"https".equals(request.getUrl().getScheme()) || (request.isForMainFrame()
                    && (!"GET".equals(request.getMethod()) || !accepts(request.getUrl())))) {
                return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", null, null);
            }
            return null;
        }

        @Override public void onPageStarted(WebView view, String url, Bitmap icon) {
            if (view == web && !accepts(Uri.parse(url))) {
                view.stopLoading();
                failed();
            }
        }

        @Override public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
            if (view == web && !accepts(Uri.parse(url))) failed(); // includes same-document SPA routes
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (view == web) progress.setVisibility(View.GONE);
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (view == web && request.isForMainFrame()) failed();
        }

        @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse error) {
            if (view == web && request.isForMainFrame()) failed();
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == web) { releaseWeb(); failed(); }
            return true;
        }
    }
}
