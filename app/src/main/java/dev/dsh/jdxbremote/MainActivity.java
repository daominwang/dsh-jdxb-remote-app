package dev.dsh.jdxbremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.crypto.Cipher;

/**
 * Lightweight WebView wrapper for the JDXB virtual-mesh ingress of dsh-desktop.
 * The access secret is never written in plaintext to disk or logs. At-rest protection is
 * AES-256-GCM under an Android Keystore key that requires fresh biometric or device-credential
 * authorization for every encrypt/decrypt and is unusable while the device is locked.
 */
public final class MainActivity extends Activity {
    private static final int PRIMARY = Color.rgb(11, 37, 69);
    private static final int ACCENT = Color.rgb(31, 111, 235);
    private static final int BACKGROUND = Color.rgb(244, 247, 251);
    private static final int SURFACE = Color.rgb(255, 255, 255);
    private static final int TEXT_PRIMARY = Color.rgb(15, 23, 42);
    private static final int TEXT_MUTED = Color.rgb(82, 98, 119);
    private static final int BORDER = Color.rgb(215, 224, 235);
    private static final int ERROR = Color.rgb(180, 35, 24);
    private static final long COOKIE_CLEAR_TIMEOUT_MS = 5000L;

    private final AuthLifecycleGuard authGuard = new AuthLifecycleGuard();
    private final CookieClearTracker cookieTracker = new CookieClearTracker();
    private final BestEffortCleanup pageCleanup = new BestEffortCleanup();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private OriginSwitchCoordinator originSwitch;
    private long originClearOperation = 0L;

    private SecretVault vault;
    private SessionSafetyStore safetyStore;
    private ExecutorService networkExecutor;
    private WebView webView;
    private View overlay;
    private EditText serverInput;
    private EditText secretInput;
    private TextView connectionSummary;
    private Button primaryButton;
    private Button logoutButton;
    private Button clearButton;
    private TextView statusText;
    private ProgressBar progress;

    private volatile boolean destroyed = false;
    private boolean loggedIn = false;
    private boolean loggedOut = false;
    private boolean secretClearPending = false;
    private boolean loading = false;
    private boolean initialAuthChecked = false;
    private boolean wasLockedInBackground = false;
    private boolean pendingReplaceSecret = false;
    private boolean pendingOriginSwitchAuth = false;
    private String pendingBaseUrl = null;
    private SecretVault.PendingDecryption pendingDecryption = null;
    private BiometricPrompt currentPrompt = null;
    private CancellationSignal authCancel = null;
    private Future<?> loginFuture = null;
    private boolean pendingSecretClearOk = false;
    private int sessionGeneration = 0;
    private volatile String currentBaseUrl = ServerUrl.DEFAULT;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(PRIMARY);
        getWindow().setNavigationBarColor(SURFACE);
        vault = new SecretVault(getApplicationContext());
        safetyStore = new SessionSafetyStore(getApplicationContext());
        loggedOut = safetyStore.isLoggedOut();
        secretClearPending = safetyStore.isSecretClearPending();
        CookieClearTracker.Purpose restoredCookiePurpose = safetyStore.pendingCookieClearPurpose();
        if (restoredCookiePurpose != null) cookieTracker.restoreRetry(restoredCookiePurpose);
        networkExecutor = Executors.newCachedThreadPool();
        // Legacy saved values (including the historical fixed default origin) normalize unchanged.
        // The coordinator starts from that canonical full origin; it only advances after a
        // confirmed reset, fresh system authorization and a successful configuration save.
        String savedUrl = vault.loadServerUrl();
        try { savedUrl = ServerUrl.normalize(savedUrl); } catch (IllegalArgumentException ignored) { savedUrl = ServerUrl.DEFAULT; }
        originSwitch = new OriginSwitchCoordinator(savedUrl);
        currentBaseUrl = originSwitch.activeOrigin();
        buildUi();
        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, false);
        WebView.setWebContentsDebuggingEnabled(false);
        serverInput.setText(currentBaseUrl);
        updateConnectionSummary();
        refreshSecretHint();
        String cleanupWarning = startupCleanupMessage();
        if (cleanupWarning != null) {
            showOverlay(cleanupWarning, true);
        } else if (vault.hasSecret()) {
            showOverlay(getString(loggedOut ? R.string.status_logged_out : R.string.status_locked), false);
        } else {
            showOverlay(getString(R.string.setup_subtitle), false);
        }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BACKGROUND);

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(PRIMARY);
        toolbar.setPadding(dp(14), 0, dp(6), 0);
        toolbar.setMinimumHeight(dp(52));
        TextView brand = new TextView(this);
        brand.setText(R.string.toolbar_title);
        brand.setTextColor(Color.WHITE);
        brand.setTextSize(17);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setSingleLine(true);
        toolbar.addView(brand, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        logoutButton = toolbarButton(getString(R.string.action_logout));
        toolbar.addView(logoutButton);
        clearButton = toolbarButton(getString(R.string.action_clear_secret));
        toolbar.addView(clearButton);
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        FrameLayout content = new FrameLayout(this);
        webView = new WebView(this);
        webView.setVisibility(View.GONE);
        webView.setBackgroundColor(SURFACE);
        configureWebView();
        content.addView(webView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(24), dp(20), dp(24));

        TextView title = new TextView(this);
        title.setText(R.string.setup_title);
        title.setTextColor(TEXT_PRIMARY);
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        form.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText(R.string.setup_subtitle);
        subtitle.setTextColor(TEXT_MUTED);
        subtitle.setTextSize(14);
        subtitle.setLineSpacing(dp(3), 1f);
        subtitle.setPadding(0, dp(8), 0, dp(18));
        form.addView(subtitle);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        card.setBackground(rounded(SURFACE, 16, BORDER));

        card.addView(label(getString(R.string.label_server)));
        serverInput = input(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, getString(R.string.hint_server));
        serverInput.setAutofillHints((String[]) null);
        serverInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        card.addView(serverInput);
        serverInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) { updateButtons(); }
        });
        card.addView(helper(getString(R.string.help_server, ServerUrl.DEFAULT)));
        connectionSummary = new TextView(this);
        connectionSummary.setTextColor(TEXT_PRIMARY);
        connectionSummary.setTextSize(12);
        connectionSummary.setTypeface(Typeface.DEFAULT_BOLD);
        connectionSummary.setLineSpacing(dp(2), 1f);
        connectionSummary.setPadding(dp(2), dp(6), dp(2), 0);
        card.addView(connectionSummary);

        TextView secretLabel = label(getString(R.string.label_secret));
        LinearLayout.LayoutParams secretLabelLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        secretLabelLp.topMargin = dp(16);
        card.addView(secretLabel, secretLabelLp);
        secretInput = input(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, getString(R.string.hint_secret_new));
        secretInput.setSaveEnabled(false);
        secretInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        secretInput.setTypeface(Typeface.MONOSPACE);
        card.addView(secretInput);
        card.addView(helper(getString(R.string.help_secret)));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        progress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(dp(24), dp(24));
        progressLp.topMargin = dp(14);
        progressLp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(progress, progressLp);

        statusText = new TextView(this);
        statusText.setTextSize(13);
        statusText.setLineSpacing(dp(2), 1f);
        statusText.setVisibility(View.GONE);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dp(12);
        card.addView(statusText, statusLp);

        primaryButton = new Button(this);
        primaryButton.setAllCaps(false);
        primaryButton.setTextColor(Color.WHITE);
        primaryButton.setTextSize(16);
        primaryButton.setTypeface(Typeface.DEFAULT_BOLD);
        primaryButton.setBackgroundTintList(ColorStateList.valueOf(ACCENT));
        primaryButton.setOnClickListener(v -> handlePrimary());
        LinearLayout.LayoutParams primaryLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        primaryLp.topMargin = dp(18);
        card.addView(primaryButton, primaryLp);

        form.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView footer = new TextView(this);
        footer.setText(R.string.help_footer);
        footer.setTextColor(TEXT_MUTED);
        footer.setTextSize(12);
        footer.setLineSpacing(dp(2), 1f);
        footer.setPadding(dp(2), dp(16), dp(2), 0);
        form.addView(footer);

        scroll.addView(form, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        overlay = scroll;
        content.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        logoutButton.setOnClickListener(v -> confirmLogout());
        clearButton.setOnClickListener(v -> confirmClearSecret());
    }

    @SuppressWarnings("deprecation")
    private void configureWebView() {
        // Preserve the same light palette as dsh-desktop even when Android is in dark mode.
        // The wrapper reports a light color-scheme environment and opts out of Force Dark /
        // algorithmic darkening without injecting CSS/JS or changing DSH's own theme setting.
        webView.setForceDarkAllowed(false);
        WebSettings settings = webView.getSettings();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            settings.setAlgorithmicDarkeningAllowed(false);
        } else {
            settings.setForceDark(WebSettings.FORCE_DARK_OFF);
        }
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setGeolocationEnabled(false);
        settings.setSaveFormData(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUserAgentString(settings.getUserAgentString() + " DSHRemoteWrapper/1.0");
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (destroyed || request == null || request.getUrl() == null || !request.isForMainFrame()) return null;
                String method = request.getMethod();
                if (method != null && !"GET".equalsIgnoreCase(method)) return null;
                if (!DesktopPaletteBootstrap.isBootstrapUrl(currentBaseUrl, request.getUrl().toString())) return null;
                WebResourceResponse response = new WebResourceResponse(
                        "text/html", "utf-8", DesktopPaletteBootstrap.openHtmlStream());
                response.setResponseHeaders(DesktopPaletteBootstrap.responseHeaders());
                return response;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (destroyed || request == null || request.getUrl() == null) return true;
                String target = request.getUrl().toString();
                JdxbNavigation.Target kind = JdxbNavigation.classify(currentBaseUrl, target);
                if (kind == JdxbNavigation.Target.INTERNAL) return false;
                // While an origin switch is being cleared/awaited, the old page may only be
                // replaced by the app's own about:blank clearing document.
                if (isOriginSwitchActive()) return true;
                if (kind == JdxbNavigation.Target.BLOCKED) {
                    Toast.makeText(getApplicationContext(), getString(R.string.navigation_blocked_toast, currentBaseUrl), Toast.LENGTH_SHORT).show();
                    return true;
                }
                if (kind == JdxbNavigation.Target.LOGIN) {
                    if (request.isForMainFrame()) {
                        view.stopLoading();
                        handleSessionExpired();
                    }
                    return true;
                }
                return false;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                if (destroyed) return;
                JdxbNavigation.Target kind = JdxbNavigation.classify(currentBaseUrl, url);
                if (isOriginSwitchActive()) {
                    if (kind != JdxbNavigation.Target.INTERNAL) view.stopLoading();
                    return;
                }
                if (kind == JdxbNavigation.Target.LOGIN) {
                    view.stopLoading();
                    handleSessionExpired();
                } else if (kind == JdxbNavigation.Target.BLOCKED) {
                    view.stopLoading();
                    handleBlockedMainFrame();
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (destroyed) return;
                if (isOriginSwitchActive()) return;
                JdxbNavigation.Target kind = JdxbNavigation.classify(currentBaseUrl, url);
                if (kind == JdxbNavigation.Target.LOGIN) { handleSessionExpired(); return; }
                if (kind == JdxbNavigation.Target.BLOCKED) { handleBlockedMainFrame(); return; }
                if (loggedIn && webView.getVisibility() == View.VISIBLE) setOverlayVisible(false);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (destroyed || request == null || !request.isForMainFrame()) return;
                if (isOriginSwitchActive()) return;
                String url = request.getUrl() == null ? "" : request.getUrl().toString();
                if (url.startsWith("about:")) return;
                onWebContentUnavailable(getString(R.string.network_unreachable, currentBaseUrl));
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                if (destroyed || request == null || errorResponse == null) return;
                if (isOriginSwitchActive()) return;
                int status = errorResponse.getStatusCode();
                String url = request.getUrl() == null ? "" : request.getUrl().toString();
                // Same-origin API calls (XHR/fetch) and navigations share the HttpOnly session.
                // A 401 while the page is logged in means the signed token expired or was rejected.
                if (status == 401 && loggedIn && JdxbNavigation.classify(currentBaseUrl, url) == JdxbNavigation.Target.ALLOWED) {
                    handleSessionExpired();
                    return;
                }
                if (!request.isForMainFrame()) return;
                if (status >= 500) {
                    onWebContentUnavailable(getString(R.string.web_server_error, status));
                }
            }
        });
    }

    private TextView label(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(TEXT_PRIMARY);
        view.setTextSize(14);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private TextView helper(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(TEXT_MUTED);
        view.setTextSize(12);
        view.setLineSpacing(dp(2), 1f);
        view.setPadding(dp(2), dp(6), dp(2), 0);
        return view;
    }

    private EditText input(int inputType, String hint) {
        EditText edit = new EditText(this);
        edit.setInputType(inputType);
        edit.setHint(hint);
        edit.setTextColor(TEXT_PRIMARY);
        edit.setHintTextColor(TEXT_MUTED);
        edit.setTextSize(16);
        edit.setSingleLine(true);
        edit.setPadding(dp(12), dp(12), dp(12), dp(12));
        edit.setBackground(rounded(BACKGROUND, 10, BORDER));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        edit.setLayoutParams(lp);
        return edit;
    }

    private Button toolbarButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(Color.WHITE);
        button.setTextSize(13);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setPadding(dp(8), 0, dp(8), 0);
        return button;
    }

    private GradientDrawable rounded(int fill, int radiusDp, int strokeColor) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radiusDp));
        drawable.setStroke(dp(1), strokeColor);
        return drawable;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override
    protected void onResume() {
        super.onResume();
        authGuard.enterForeground();
        if (destroyed) return;
        if (wasLockedInBackground) {
            wasLockedInBackground = false;
            if (cleanupRetryPending()) {
                showOverlay(startupCleanupMessage(), true);
            } else if (vault.hasSecret() && !loggedOut && !loggedIn && !authGuard.isPromptActive()
                    && !cookieTracker.isInFlight() && !isOriginSwitchActive()) {
                requestAuthentication(getString(R.string.auth_subtitle_auto), false, null);
            }
        } else if (!initialAuthChecked) {
            initialAuthChecked = true;
            if (vault.hasSecret() && !loggedOut && !cleanupRetryPending()
                    && !cookieTracker.isInFlight() && !isOriginSwitchActive()) {
                requestAuthentication(getString(R.string.auth_subtitle_auto), false, null);
            }
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        boolean interruptedAuth = authGuard.isPromptActive();
        // Leaving the foreground invalidates the current attempt id immediately. Even if the
        // system already accepted a biometric/credential and delivers success later, that stale
        // callback is ignored and no cipher is used to decrypt, save or log in while backgrounded.
        authGuard.leaveForeground();
        if (destroyed || isChangingConfigurations()) return;
        if (interruptedAuth) {
            CancellationSignal cancel = authCancel;
            authCancel = null;
            currentPrompt = null;
            if (cancel != null) {
                try { cancel.cancel(); } catch (RuntimeException ignored) {}
            }
        }
        if (loggedIn || loading || interruptedAuth) {
            invalidateLoginInFlight();
            clearPendingAuthentication();
            loggedIn = false;
            loading = false;
            wasLockedInBackground = true;
            safeAboutBlank();
            showOverlay(getString(R.string.status_locked_background), false);
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        authGuard.leaveForeground();
        invalidateLoginInFlight();
        if (authCancel != null) {
            try { authCancel.cancel(); } catch (RuntimeException ignored) {}
            authCancel = null;
        }
        clearPendingAuthentication();
        uiHandler.removeCallbacksAndMessages(null);
        if (networkExecutor != null) networkExecutor.shutdownNow();
        if (webView != null) {
            webView.stopLoading();
            if (webView.getParent() instanceof ViewGroup) ((ViewGroup) webView.getParent()).removeView(webView);
            webView.destroy();
        }
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (webView != null && webView.getVisibility() == View.VISIBLE && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    private void handlePrimary() {
        if (loading || authGuard.isPromptActive() || cookieTracker.isInFlight() || destroyed || originSwitch == null) return;
        OriginSwitchCoordinator.State state = originSwitch.state();
        if (state == OriginSwitchCoordinator.State.AWAITING_CONFIRMATION
                || state == OriginSwitchCoordinator.State.CLEARING
                || state == OriginSwitchCoordinator.State.COMMITTING) return;
        String base;
        try {
            base = ServerUrl.normalize(serverInput.getText().toString());
        } catch (IllegalArgumentException e) {
            showOverlay(e.getMessage(), true);
            serverInput.requestFocus();
            return;
        }
        CharSequence candidate = secretInput.getText();
        boolean replace = candidate != null && candidate.length() > 0;
        if (replace) {
            char[] chars = charsOf(candidate);
            try { SecretPolicy.validate(chars); }
            catch (IllegalArgumentException e) { showOverlay(e.getMessage(), true); secretInput.requestFocus(); return; }
            finally { Arrays.fill(chars, '\0'); }
        } else if (!vault.hasSecret()) {
            showOverlay(getString(R.string.secret_required), true);
            secretInput.requestFocus();
            return;
        }
        // Safe retry after a failed old-session clear: this exact target was already confirmed,
        // but no key was read/saved and no secret was sent. Only retry clearing the old session.
        if (state == OriginSwitchCoordinator.State.CLEAR_FAILED && base.equals(originSwitch.pendingOrigin())) {
            long retryOperation = originSwitch.retryClear();
            if (retryOperation == 0L) return;
            startOriginSwitchClear(retryOperation);
            return;
        }
        // After a confirmed clear, this target only needs a brand-new system authentication.
        if (state == OriginSwitchCoordinator.State.AWAITING_AUTH && base.equals(originSwitch.pendingOrigin())) {
            requestAuthentication(getString(R.string.origin_change_auth_subtitle), replace, base, true);
            return;
        }
        if (state != OriginSwitchCoordinator.State.IDLE) originSwitch.abandon();
        OriginSwitchCoordinator.BeginResult decision = originSwitch.begin(base);
        if (decision == OriginSwitchCoordinator.BeginResult.SAME_ORIGIN) {
            // Canonical equivalent of the active origin: keep the existing unlock/save path.
            requestAuthentication(getString(replace ? R.string.auth_subtitle_save : R.string.auth_subtitle_auto), replace, base);
        } else if (decision == OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED) {
            showOriginChangeConfirmation();
        }
    }

    private void showOriginChangeConfirmation() {
        if (destroyed || originSwitch == null || originSwitch.state() != OriginSwitchCoordinator.State.AWAITING_CONFIRMATION) return;
        final String current = originSwitch.activeOrigin();
        final String target = originSwitch.pendingOrigin();
        if (target == null) return;
        final String message = OriginSwitchCoordinator.confirmationMessage(
                getString(R.string.origin_change_confirm), current, target);
        new AlertDialog.Builder(this)
                .setTitle(R.string.origin_change_title)
                .setMessage(message)
                .setCancelable(true)
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> cancelOriginChangeConfirmation())
                .setOnCancelListener(dialog -> cancelOriginChangeConfirmation())
                .setPositiveButton(R.string.origin_change_confirm_action, (dialog, which) -> confirmOriginChange(target))
                .show();
    }

    private void cancelOriginChangeConfirmation() {
        if (originSwitch != null && originSwitch.state() == OriginSwitchCoordinator.State.AWAITING_CONFIRMATION) {
            originSwitch.cancelConfirmation();
        }
        if (!destroyed) updateButtons();
    }

    private void confirmOriginChange(String confirmedTarget) {
        if (destroyed || originSwitch == null || originSwitch.state() != OriginSwitchCoordinator.State.AWAITING_CONFIRMATION) return;
        if (confirmedTarget == null || !confirmedTarget.equals(originSwitch.pendingOrigin())) return;
        long operation = originSwitch.confirm();
        if (operation == 0L) return;
        startOriginSwitchClear(operation);
    }

    /** Positive confirmation: invalidate every old session/attempt before touching cookies. */
    private void startOriginSwitchClear(long operation) {
        if (destroyed || originSwitch == null || originSwitch.state() != OriginSwitchCoordinator.State.CLEARING
                || originSwitch.clearOperation() != operation) return;
        originClearOperation = operation;
        safetyStore.setPendingCookieClear(CookieClearTracker.Purpose.ORIGIN_CHANGE);
        invalidateLoginInFlight();
        cancelActiveAuthentication();
        clearPendingAuthentication();
        loggedIn = false;
        loading = false;
        // Suppress automatic re-login to the old saved address while this switch is pending or
        // cancelled after clearing; only an explicit fresh verification may continue it.
        loggedOut = true;
        safetyStore.setLoggedOut(true);
        wasLockedInBackground = false;
        safeAboutBlank();
        beginCookieClear(CookieClearTracker.Purpose.ORIGIN_CHANGE);
    }

    /** Cancels an in-progress prompt/cipher attempt while staying foreground; late callbacks are stale. */
    private void cancelActiveAuthentication() {
        authGuard.invalidateActiveAttempt();
        // The framework BiometricPrompt is cancelled through its CancellationSignal; the guard
        // has already invalidated the attempt id so any late callback is ignored.
        currentPrompt = null;
        CancellationSignal cancel = authCancel;
        authCancel = null;
        if (cancel != null) {
            try { cancel.cancel(); } catch (RuntimeException ignored) {}
        }
    }

    private void requestAuthentication(String subtitle, boolean replaceSecret, String explicitBaseUrl) {
        requestAuthentication(subtitle, replaceSecret, explicitBaseUrl, false);
    }

    private void requestAuthentication(String subtitle, boolean replaceSecret, String explicitBaseUrl, boolean originSwitchAuth) {
        if (destroyed || !authGuard.isForeground() || authGuard.isPromptActive() || cookieTracker.isInFlight()) return;
        final String authTarget;
        try {
            // Auto flows always target the active saved origin. Manual submissions pass their
            // already normalized target; never re-read an editable field after authorization.
            authTarget = ServerUrl.normalize(explicitBaseUrl != null ? explicitBaseUrl : currentBaseUrl);
        } catch (IllegalArgumentException e) {
            clearPendingAuthentication();
            setBusy(false);
            showOverlay(e.getMessage(), true);
            return;
        }
        if (originSwitchAuth) {
            if (originSwitch == null || !originSwitch.isAwaitingAuthFor(authTarget)) return;
        } else if (originSwitch != null && originSwitch.state() != OriginSwitchCoordinator.State.IDLE) {
            return;
        }
        if (!vault.isDeviceSecure()) {
            clearPendingAuthentication();
            setBusy(false);
            String reason = getString(R.string.auth_not_secure);
            showOverlay(originSwitchAuth ? getString(R.string.origin_switch_failed_kept_old, reason) : reason, true);
            return;
        }
        Cipher cipher;
        SecretVault.PendingDecryption decryptSpec = null;
        try {
            if (replaceSecret) {
                cipher = vault.beginEncryption();
            } else {
                decryptSpec = vault.beginDecryption();
                cipher = decryptSpec.cipher();
            }
        } catch (SecretVault.VaultException e) {
            clearPendingAuthentication();
            setBusy(false);
            showOverlay(originSwitchAuth ? switchFailureMessage(e.reason) : vaultFailureMessage(e.reason), true);
            return;
        } catch (RuntimeException e) {
            clearPendingAuthentication();
            setBusy(false);
            String reason = getString(R.string.vault_unavailable);
            showOverlay(originSwitchAuth ? getString(R.string.origin_switch_failed_kept_old, reason) : reason, true);
            return;
        }
        final int attempt = authGuard.beginPrompt();
        if (attempt == 0) {
            clearPendingAuthentication();
            setBusy(false);
            return;
        }
        pendingBaseUrl = authTarget;
        pendingReplaceSecret = replaceSecret;
        pendingOriginSwitchAuth = originSwitchAuth;
        pendingDecryption = decryptSpec;
        setBusy(true);
        setStatus(getString(R.string.auth_waiting), false);
        try {
            BiometricPrompt.Builder builder = new BiometricPrompt.Builder(this)
                    .setTitle(getString(R.string.auth_title))
                    .setSubtitle(subtitle)
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG | BiometricManager.Authenticators.DEVICE_CREDENTIAL);
            currentPrompt = builder.build();
            authCancel = new CancellationSignal();
            // The Keystore key is auth-per-use: the cipher is cryptographically unusable until
            // this exact CryptoObject has been authorized by biometric or device credential.
            BiometricPrompt.CryptoObject crypto = new BiometricPrompt.CryptoObject(cipher);
            currentPrompt.authenticate(crypto, authCancel, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    // A callback from an attempt invalidated by onStop, a duplicate callback, or
                    // anything delivered without foreground state is ignored before touching any
                    // ciphertext or plaintext.
                    if (!authGuard.acceptSuccess(attempt)) return;
                    authCancel = null;
                    currentPrompt = null;
                    if (destroyed) { clearPendingAuthentication(); return; }
                    if (isFinishing() || isDestroyed()) { lockAfterAuthenticationInterrupted(); return; }
                    BiometricPrompt.CryptoObject authorized = result == null ? null : result.getCryptoObject();
                    Cipher authorizedCipher = authorized == null ? null : authorized.getCipher();
                    if (authorizedCipher == null) {
                        boolean switchAuth = pendingOriginSwitchAuth;
                        clearPendingAuthentication();
                        setBusy(false);
                        String reason = getString(R.string.vault_auth_required);
                        showOverlay(switchAuth ? getString(R.string.origin_switch_failed_kept_old, reason) : reason, true);
                        return;
                    }
                    onUserAuthenticated(authorizedCipher);
                }

                @Override
                public void onAuthenticationError(int errorCode, CharSequence errString) {
                    if (!authGuard.acceptError(attempt)) return;
                    authCancel = null;
                    currentPrompt = null;
                    boolean switchAuth = pendingOriginSwitchAuth;
                    clearPendingAuthentication();
                    if (destroyed) return;
                    setBusy(false);
                    showOverlay(getString(switchAuth ? R.string.origin_change_auth_cancelled : R.string.auth_cancelled), true);
                }

                @Override
                public void onAuthenticationFailed() {
                    // Non-terminal retry while the same foreground attempt stays active. Stale
                    // callbacks from an interrupted prompt are ignored here too.
                    if (!authGuard.isActiveAttempt(attempt)) return;
                }
            });
        } catch (RuntimeException e) {
            if (!authGuard.acceptError(attempt)) return;
            authCancel = null;
            currentPrompt = null;
            boolean switchAuth = pendingOriginSwitchAuth;
            clearPendingAuthentication();
            setBusy(false);
            String reason = getString(R.string.auth_not_secure);
            showOverlay(switchAuth ? getString(R.string.origin_switch_failed_kept_old, reason) : reason, true);
        }
    }

    /** Keeps the content hidden and requires fresh verification after an invalid success. */
    private void lockAfterAuthenticationInterrupted() {
        boolean switchAuth = pendingOriginSwitchAuth;
        clearPendingAuthentication();
        loggedIn = false;
        loading = false;
        wasLockedInBackground = true;
        safeAboutBlank();
        setBusy(false);
        showOverlay(getString(switchAuth ? R.string.origin_change_auth_cancelled : R.string.status_locked_background), switchAuth);
    }

    private void onUserAuthenticated(Cipher authorizedCipher) {
        if (destroyed) { clearPendingAuthentication(); return; }
        if (!authGuard.isForeground() || isFinishing() || isDestroyed()) {
            lockAfterAuthenticationInterrupted();
            return;
        }
        String base;
        boolean replace = pendingReplaceSecret;
        boolean originSwitchAuth = pendingOriginSwitchAuth;
        SecretVault.PendingDecryption pending = pendingDecryption;
        try {
            base = pendingBaseUrl != null ? ServerUrl.normalize(pendingBaseUrl) : ServerUrl.normalize(currentBaseUrl);
        } catch (IllegalArgumentException e) {
            clearPendingAuthentication();
            setBusy(false);
            showOverlay(e.getMessage(), true);
            return;
        }
        clearPendingAuthentication();
        if (authorizedCipher == null) {
            setBusy(false);
            showOverlay(getString(R.string.vault_auth_required), true);
            return;
        }
        if (originSwitchAuth) {
            // Only this fresh authorization for the pending target may start a save. A stale or
            // mis-targeted callback never decrypts, saves or sends an access secret.
            if (originSwitch == null || !originSwitch.isAwaitingAuthFor(base)) {
                setBusy(false);
                showOverlay(getString(R.string.origin_change_auth_cancelled), true);
                return;
            }
        } else if (originSwitch == null || originSwitch.state() != OriginSwitchCoordinator.State.IDLE) {
            setBusy(false);
            showOverlay(getString(R.string.auth_cancelled), true);
            return;
        }
        long commitToken = 0L;
        if (originSwitchAuth) {
            commitToken = originSwitch.beginCommit(base);
            if (commitToken == 0L) {
                setBusy(false);
                showOverlay(getString(R.string.origin_change_auth_cancelled), true);
                return;
            }
        }
        if (replace) {
            byte[] secretBytes = null;
            try {
                char[] chars = charsOf(secretInput.getText());
                try {
                    if (chars.length == 0) throw new IllegalArgumentException(getString(R.string.secret_required));
                    SecretPolicy.validate(chars);
                    secretBytes = SecretVault.utf8ForTransport(chars);
                } finally {
                    Arrays.fill(chars, '\0');
                }
                // The same one-shot authorized cipher both encrypts the new secret and writes the
                // URL/ciphertext/IV triple through rollback-aware ConfigCommitGuard (best-effort
                // in-process rollback, not a crash transaction). The just-entered plaintext goes
                // straight to the login POST; no second unlock is needed to read back what was saved.
                vault.saveSecret(authorizedCipher, secretBytes, base);
            } catch (IllegalArgumentException e) {
                if (secretBytes != null) Arrays.fill(secretBytes, (byte) 0);
                if (originSwitchAuth) originSwitch.commitFailed(commitToken);
                setBusy(false);
                showOverlay(originSwitchAuth ? getString(R.string.origin_switch_failed_kept_old, e.getMessage()) : e.getMessage(), true);
                return;
            } catch (SecretVault.VaultException e) {
                if (secretBytes != null) Arrays.fill(secretBytes, (byte) 0);
                if (originSwitchAuth) originSwitch.commitFailed(commitToken);
                setBusy(false);
                showOverlay(originSwitchAuth ? switchFailureMessage(e.reason) : vaultFailureMessage(e.reason), true);
                return;
            }
            if (originSwitchAuth && !originSwitch.commitSucceeded(commitToken)) {
                if (secretBytes != null) Arrays.fill(secretBytes, (byte) 0);
                setBusy(false);
                showOverlay(getString(R.string.origin_switch_failed_kept_old, getString(R.string.vault_unavailable)), true);
                return;
            }
            secretInput.setText("");
            refreshSecretHint();
            loggedOut = false;
            secretClearPending = false;
            safetyStore.setLoggedOut(false);
            safetyStore.setSecretClearPending(false);
            serverInput.setText(base);
            currentBaseUrl = base;
            updateConnectionSummary();
            performLogin(base, secretBytes);
            return;
        }
        byte[] secretBytes = null;
        try {
            if (pending == null) throw new SecretVault.VaultException("AUTH_REQUIRED");
            secretBytes = vault.completeDecryption(pending, authorizedCipher);
            if (secretBytes == null || secretBytes.length == 0) throw new SecretVault.VaultException("CIPHERTEXT_CORRUPT");
            vault.saveServerUrl(base);
        } catch (SecretVault.VaultException e) {
            if (secretBytes != null) Arrays.fill(secretBytes, (byte) 0);
            if (originSwitchAuth) originSwitch.commitFailed(commitToken);
            setBusy(false);
            showOverlay(originSwitchAuth ? switchFailureMessage(e.reason) : vaultFailureMessage(e.reason), true);
            return;
        }
        if (originSwitchAuth && !originSwitch.commitSucceeded(commitToken)) {
            if (secretBytes != null) Arrays.fill(secretBytes, (byte) 0);
            setBusy(false);
            showOverlay(getString(R.string.origin_switch_failed_kept_old, getString(R.string.vault_unavailable)), true);
            return;
        }
        loggedOut = false;
        secretClearPending = false;
        safetyStore.setLoggedOut(false);
        safetyStore.setSecretClearPending(false);
        serverInput.setText(base);
        currentBaseUrl = base;
        updateConnectionSummary();
        performLogin(base, secretBytes);
    }

    private void performLogin(String base, byte[] secretUtf8) {
        if (destroyed) { Arrays.fill(secretUtf8, (byte) 0); return; }
        loading = true;
        setBusy(true);
        setStatus(getString(R.string.status_logging_in), false);
        final int generation = ++sessionGeneration;
        SecretWipeTask task = new SecretWipeTask(secretUtf8, () -> {
            JdxbClient.Result result = JdxbClient.login(base, secretUtf8);
            runOnUiThread(() -> {
                if (destroyed || generation != sessionGeneration) return;
                loginFuture = null;
                loading = false;
                setBusy(false);
                onLoginResult(base, result);
            });
            return result;
        });
        try {
            loginFuture = task;
            networkExecutor.execute(task);
        } catch (RuntimeException e) {
            // Rejected before start: FutureTask.done() wipes via cancel(), and the explicit fill
            // below also covers any implementation that declines to cancel.
            task.cancel(true);
            Arrays.fill(secretUtf8, (byte) 0);
            loginFuture = null;
            loading = false;
            setBusy(false);
            showOverlay(getString(R.string.network_unreachable, base), true);
        }
    }

    private void onLoginResult(String base, JdxbClient.Result result) {
        if (result.kind == JdxbClient.Kind.SUCCESS) {
            CookieManager cookieManager = CookieManager.getInstance();
            cookieManager.setCookie(base + "/", result.setCookie);
            cookieManager.flush();
            loggedIn = true;
            loggedOut = false;
            safetyStore.setLoggedOut(false);
            wasLockedInBackground = false;
            setStatus("", false);
            setOverlayVisible(false);
            webView.setVisibility(View.VISIBLE);
            currentBaseUrl = base;
            webView.stopLoading();
            webView.loadUrl(DesktopPaletteBootstrap.urlFor(base));
            return;
        }
        loggedIn = false;
        String message;
        switch (result.kind) {
            case INVALID_SECRET:
                message = getString(R.string.login_invalid);
                break;
            case RATE_LIMITED:
                message = result.retryAfterSec > 0 ? getString(R.string.login_rate_limited_wait, result.retryAfterSec) : getString(R.string.login_rate_limited);
                break;
            case TIMEOUT:
                message = getString(R.string.login_timeout, base);
                break;
            case SERVER_ERROR:
                message = getString(R.string.web_server_error, result.status);
                break;
            case NETWORK_UNREACHABLE:
                message = getString(R.string.network_unreachable, base);
                break;
            default:
                message = result.status > 0
                        ? getString(R.string.login_unexpected, result.status)
                        : getString(R.string.login_local_failed);
        }
        showOverlay(message, true);
    }

    private void handleSessionExpired() {
        if (destroyed || loading || authGuard.isPromptActive() || cookieTracker.isInFlight() || isOriginSwitchActive()) return;
        invalidateLoginInFlight();
        clearPendingAuthentication();
        loggedIn = false;
        safeAboutBlank();
        if (cleanupRetryPending()) {
            showOverlay(startupCleanupMessage(), true);
            return;
        }
        showOverlay(getString(R.string.status_session_expired), false);
        requestAuthentication(getString(R.string.auth_subtitle_auto), false, null);
    }

    private void handleBlockedMainFrame() {
        if (destroyed || isOriginSwitchActive()) return;
        invalidateLoginInFlight();
        clearPendingAuthentication();
        loggedIn = false;
        loading = false;
        safeAboutBlank();
        setBusy(false);
        showOverlay(getString(R.string.navigation_blocked, currentBaseUrl), true);
    }

    private void onWebContentUnavailable(String message) {
        if (destroyed || isOriginSwitchActive()) return;
        invalidateLoginInFlight();
        loggedIn = false;
        loading = false;
        safeAboutBlank();
        showOverlay(message, true);
    }

    private void confirmLogout() {
        if (loading || authGuard.isPromptActive() || cookieTracker.isInFlight() || destroyed) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.action_logout)
                .setMessage(R.string.logout_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.action_logout, (dialog, which) -> logoutAndClearCookie())
                .show();
    }

    private void confirmClearSecret() {
        if (loading || authGuard.isPromptActive() || cookieTracker.isInFlight() || destroyed) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.action_clear_secret)
                .setMessage(R.string.clear_secret_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.action_clear_secret, (dialog, which) -> clearSecretAndSession())
                .show();
    }

    private void logoutAndClearCookie() {
        if (destroyed || loading || authGuard.isPromptActive() || cookieTracker.isInFlight()) return;
        if (originSwitch != null && !originSwitch.abandon()) return;
        safetyStore.setPendingCookieClear(CookieClearTracker.Purpose.LOGOUT);
        invalidateLoginInFlight();
        clearPendingAuthentication();
        sessionGeneration++;
        loggedIn = false;
        loading = false;
        loggedOut = true;
        safetyStore.setLoggedOut(true);
        wasLockedInBackground = false;
        safeAboutBlank();
        secretInput.setText("");
        setBusy(false);
        refreshSecretHint();
        beginCookieClear(CookieClearTracker.Purpose.LOGOUT);
    }

    private void clearSecretAndSession() {
        if (destroyed || loading || authGuard.isPromptActive() || cookieTracker.isInFlight()) return;
        if (originSwitch != null && !originSwitch.abandon()) return;
        safetyStore.setPendingCookieClear(CookieClearTracker.Purpose.CLEAR_SECRET);
        invalidateLoginInFlight();
        clearPendingAuthentication();
        sessionGeneration++;
        loggedIn = false;
        loading = false;
        loggedOut = false;
        safetyStore.setLoggedOut(false);
        wasLockedInBackground = false;
        safeAboutBlank();
        boolean secretCleared = vault.clearSecret();
        pendingSecretClearOk = secretCleared;
        secretClearPending = !secretCleared;
        safetyStore.setSecretClearPending(secretClearPending);
        secretInput.setText("");
        setBusy(false);
        refreshSecretHint();
        beginCookieClear(CookieClearTracker.Purpose.CLEAR_SECRET);
    }

    /**
     * Clears WebStorage/cache best-effort, then removes all cookies asynchronously. Success is
     * recorded only when the CookieManager callback reports Boolean.TRUE and flush() completes
     * without throwing. removed=false, a thrown exception, a five-second timeout, or a stale
     * callback never produce a success message.
     */
    private void beginCookieClear(CookieClearTracker.Purpose purpose) {
        final int requestId = cookieTracker.begin(purpose);
        if (requestId == 0) {
            if (purpose == CookieClearTracker.Purpose.ORIGIN_CHANGE) handleOriginCookieResult(false);
            return;
        }
        safetyStore.setPendingCookieClear(purpose);
        clearPageStorageBestEffort();
        showOverlay(getString(purpose == CookieClearTracker.Purpose.ORIGIN_CHANGE
                ? R.string.origin_change_clearing : R.string.status_clearing_session), false);
        final CookieManager cookieManager;
        try {
            cookieManager = CookieManager.getInstance();
        } catch (RuntimeException e) {
            finishCookieClear(requestId, false);
            return;
        }
        uiHandler.postDelayed(() -> finishCookieClear(requestId, false), COOKIE_CLEAR_TIMEOUT_MS);
        try {
            cookieManager.removeAllCookies(removed -> {
                boolean persisted = false;
                if (Boolean.TRUE.equals(removed)) {
                    try {
                        // Only flush after removal actually completed, so the persistent cookie
                        // store cannot be written with a still-present session cookie.
                        cookieManager.flush();
                        persisted = true;
                    } catch (RuntimeException ignored) {
                        persisted = false;
                    }
                }
                finishCookieClear(requestId, persisted);
            });
        } catch (RuntimeException e) {
            finishCookieClear(requestId, false);
        }
    }

    private void finishCookieClear(final int requestId, final boolean confirmed) {
        if (destroyed) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            uiHandler.post(() -> finishCookieClear(requestId, confirmed));
            return;
        }
        CookieClearTracker.Result result = cookieTracker.complete(requestId, confirmed);
        if (result == CookieClearTracker.Result.STALE) return;
        if (result == CookieClearTracker.Result.SUCCESS) {
            safetyStore.setPendingCookieClear(null);
        }
        uiHandler.removeCallbacksAndMessages(null);
        CookieClearTracker.Purpose purpose = cookieTracker.lastPurpose();
        if (purpose == CookieClearTracker.Purpose.ORIGIN_CHANGE) {
            handleOriginCookieResult(result == CookieClearTracker.Result.SUCCESS);
            return;
        }
        if (result == CookieClearTracker.Result.SUCCESS) {
            if (purpose == CookieClearTracker.Purpose.LOGOUT) {
                showOverlay(withCleanupWarning(getString(R.string.status_logged_out)), false);
            } else if (pendingSecretClearOk) {
                showOverlay(withCleanupWarning(getString(R.string.status_secret_cleared)), false);
            } else {
                showOverlay(getString(R.string.status_secret_clear_failed), true);
            }
            return;
        }
        if (purpose == CookieClearTracker.Purpose.LOGOUT) {
            showOverlay(getString(R.string.status_cookie_clear_failed_logout), true);
        } else if (pendingSecretClearOk) {
            showOverlay(getString(R.string.status_secret_cleared_cookie_failed), true);
        } else {
            showOverlay(getString(R.string.status_secret_and_cookie_clear_failed), true);
        }
    }

    /**
     * Outcome of clearing the old origin's WebView session. Only a CookieManager-confirmed
     * removal + flush counts as CLEARED. Failure/timeout never switches the active origin, never
     * reads/saves/sends an access secret and leaves an explicit retry entry (CLEAR_FAILED).
     * CLEARED only starts a brand-new BiometricPrompt/CryptoObject for the already-confirmed
     * target; nothing is decrypted and no request is sent before that fresh authorization.
     */
    private void handleOriginCookieResult(boolean confirmed) {
        if (destroyed || originSwitch == null) return;
        OriginSwitchCoordinator.ClearResult outcome = originSwitch.onClearResult(originClearOperation, confirmed);
        if (outcome == OriginSwitchCoordinator.ClearResult.STALE) return;
        if (outcome == OriginSwitchCoordinator.ClearResult.FAILED) {
            String target = originSwitch.pendingOrigin();
            String message = target != null
                    ? getString(R.string.origin_change_clear_failed, target)
                    : getString(R.string.origin_change_clear_failed_generic);
            showOverlay(message, true);
            return;
        }
        String target = originSwitch.pendingOrigin();
        if (target == null) return;
        // Only the CookieManager callback + flush result is confirmed. WebStorage/cache/history/
        // form cleanup is requested best-effort and may report an unconfirmed warning suffix.
        showOverlay(withCleanupWarning(getString(R.string.origin_change_cleared_waiting, target)), false);
        if (!authGuard.isForeground() || isFinishing() || isDestroyed()) return;
        if (cleanupRetryPending()) {
            showOverlay(startupCleanupMessage(), true);
            return;
        }
        boolean replace = secretInput != null && secretInput.getText() != null && secretInput.getText().length() > 0;
        requestAuthentication(getString(R.string.origin_change_auth_subtitle), replace, target, true);
    }

    private void clearPageStorageBestEffort() {
        pageCleanup.reset();
        pageCleanup.attempt(BestEffortCleanup.Step.WEB_STORAGE, () -> WebStorage.getInstance().deleteAllData());
        if (webView != null) {
            pageCleanup.attempt(BestEffortCleanup.Step.WEB_CACHE, () -> webView.clearCache(true));
            pageCleanup.attempt(BestEffortCleanup.Step.HISTORY, () -> webView.clearHistory());
            pageCleanup.attempt(BestEffortCleanup.Step.FORM_DATA, () -> webView.clearFormData());
        }
    }

    /** Adds an explicit residual-data warning only when a best-effort cleanup call threw. */
    private String withCleanupWarning(String message) {
        return pageCleanup.hadFailure() ? message + getString(R.string.cleanup_best_effort_warning) : message;
    }

    /** True while a previous logout/clear/switch cleanup still lacks a confirmed success. */
    private boolean cleanupRetryPending() {
        return cookieTracker.needsRetry() || secretClearPending;
    }

    /** Persistent warning shown instead of auto-login while cleanup still needs confirmation. */
    private String startupCleanupMessage() {
        boolean cookiePending = cookieTracker.needsRetry();
        CookieClearTracker.Purpose purpose = cookiePending ? cookieTracker.lastPurpose() : null;
        if (purpose == CookieClearTracker.Purpose.LOGOUT) {
            return getString(R.string.status_cookie_clear_failed_logout);
        }
        if (purpose == CookieClearTracker.Purpose.CLEAR_SECRET) {
            return getString(secretClearPending
                    ? R.string.status_secret_and_cookie_clear_failed
                    : R.string.status_secret_cleared_cookie_failed);
        }
        if (purpose == CookieClearTracker.Purpose.ORIGIN_CHANGE) {
            return getString(R.string.origin_change_clear_failed_generic);
        }
        if (secretClearPending) return getString(R.string.status_secret_clear_failed);
        return null;
    }

    private void invalidateLoginInFlight() {
        sessionGeneration++;
        if (loginFuture != null) {
            loginFuture.cancel(true);
            loginFuture = null;
        }
    }

    /** Drops any CryptoObject ciphertext handle or target URL from an abandoned prompt. */
    private void clearPendingAuthentication() {
        pendingBaseUrl = null;
        pendingReplaceSecret = false;
        pendingOriginSwitchAuth = false;
        pendingDecryption = null;
    }

    /** True while a confirmed/pending origin switch has not yet committed its new configuration. */
    private boolean isOriginSwitchActive() {
        return originSwitch != null && originSwitch.state() != OriginSwitchCoordinator.State.IDLE;
    }

    /** Connection summary always displays the actual canonical full origin currently in force. */
    private void updateConnectionSummary() {
        if (connectionSummary != null) {
            connectionSummary.setText(getString(R.string.connection_summary, currentBaseUrl));
        }
    }

    private void safeAboutBlank() {
        if (webView != null) {
            webView.stopLoading();
            webView.loadUrl("about:blank");
        }
    }

    private void refreshSecretHint() {
        boolean has = vault.hasSecret();
        secretInput.setHint(getString(has ? R.string.hint_secret_saved : R.string.hint_secret_new));
        updateButtons();
    }

    private void updateButtons() {
        boolean has = vault.hasSecret();
        boolean clearing = cookieTracker.isInFlight();
        boolean retryCookie = cookieTracker.needsRetry();
        boolean retryAvailable = !loading && !authGuard.isPromptActive() && !clearing;
        boolean retryOriginClear = false;
        boolean retryOriginAuth = false;
        if (originSwitch != null && serverInput != null && primaryButton != null) {
            String pending = originSwitch.pendingOrigin();
            if (pending != null) {
                try {
                    boolean sameSubmitted = pending.equals(ServerUrl.normalize(serverInput.getText().toString()));
                    retryOriginClear = sameSubmitted && originSwitch.state() == OriginSwitchCoordinator.State.CLEAR_FAILED;
                    retryOriginAuth = sameSubmitted && originSwitch.state() == OriginSwitchCoordinator.State.AWAITING_AUTH;
                } catch (IllegalArgumentException ignored) {}
            }
        }
        if (retryOriginClear) {
            primaryButton.setText(getString(R.string.action_retry_origin_clear));
        } else if (retryOriginAuth) {
            primaryButton.setText(getString(R.string.action_retry_origin_connect));
        } else {
            primaryButton.setText(getString(has ? R.string.action_unlock_and_connect : R.string.action_save_and_connect));
        }
        boolean retryLogout = retryCookie && cookieTracker.lastPurpose() == CookieClearTracker.Purpose.LOGOUT;
        logoutButton.setEnabled(retryAvailable && (has || loggedIn || retryLogout));
        logoutButton.setText(getString(retryCookie && !loggedIn && !clearing
                ? R.string.action_retry_cookie_clear : R.string.action_logout));
        // Keep a clear/retry entry available after any unconfirmed cookie or vault teardown.
        clearButton.setEnabled(retryAvailable && (has || loggedIn || secretClearPending || retryCookie));
        if (!has && !loggedIn && (retryCookie || secretClearPending)) {
            clearButton.setText(getString(retryCookie && !secretClearPending
                    ? R.string.action_retry_cookie_clear : R.string.action_retry_clear));
        } else {
            clearButton.setText(getString(R.string.action_clear_secret));
        }
        logoutButton.setAlpha(logoutButton.isEnabled() ? 1f : 0.45f);
        clearButton.setAlpha(clearButton.isEnabled() ? 1f : 0.45f);
    }

    private void setBusy(boolean busy) {
        boolean enabled = !busy && !cookieTracker.isInFlight();
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        primaryButton.setEnabled(enabled);
        primaryButton.setAlpha(enabled ? 1f : 0.6f);
        serverInput.setEnabled(enabled);
        secretInput.setEnabled(enabled);
        updateButtons();
    }

    private void showOverlay(String message, boolean error) {
        boolean enabled = !cookieTracker.isInFlight();
        if (webView != null) webView.setVisibility(View.GONE);
        if (overlay != null) overlay.setVisibility(View.VISIBLE);
        if (progress != null) progress.setVisibility(View.GONE);
        if (primaryButton != null) {
            primaryButton.setEnabled(enabled);
            primaryButton.setAlpha(enabled ? 1f : 0.6f);
        }
        if (serverInput != null) serverInput.setEnabled(enabled);
        if (secretInput != null) secretInput.setEnabled(enabled);
        if (message != null && !message.isEmpty()) setStatus(message, error);
        updateButtons();
    }

    private void setOverlayVisible(boolean visible) {
        overlay.setVisibility(visible ? View.VISIBLE : View.GONE);
        webView.setVisibility(visible ? View.GONE : View.VISIBLE);
    }

    private void setStatus(String message, boolean error) {
        if (statusText == null) return;
        if (message == null || message.isEmpty()) {
            statusText.setVisibility(View.GONE);
            return;
        }
        statusText.setText(message);
        statusText.setTextColor(error ? ERROR : TEXT_MUTED);
        statusText.setVisibility(View.VISIBLE);
    }

    private String vaultFailureMessage(String reason) {
        if ("NO_SECRET".equals(reason)) return getString(R.string.secret_required);
        if ("AUTH_REQUIRED".equals(reason)) return getString(R.string.vault_auth_required);
        if ("KEY_INVALIDATED".equals(reason) || "KEY_MISSING".equals(reason)) return getString(R.string.vault_key_invalidated);
        if ("CIPHERTEXT_CORRUPT".equals(reason)) return getString(R.string.vault_corrupt);
        if ("PREFS_WRITE_FAILED".equals(reason)) return getString(R.string.vault_prefs_write_failed);
        if ("PREFS_WRITE_ROLLBACK_UNCONFIRMED".equals(reason)) return getString(R.string.vault_rollback_unconfirmed);
        return getString(R.string.vault_unavailable);
    }

    /**
     * Origin-switch failures must not claim the old configuration was preserved when the vault
     * explicitly reports that rollback could not be confirmed. No failure here logs in or sends
     * an access secret to the new origin.
     */
    private String switchFailureMessage(String rawReason) {
        String message = vaultFailureMessage(rawReason);
        if ("PREFS_WRITE_ROLLBACK_UNCONFIRMED".equals(rawReason)) {
            return getString(R.string.origin_switch_rollback_unconfirmed, message);
        }
        return getString(R.string.origin_switch_failed_kept_old, message);
    }

    private static char[] charsOf(CharSequence text) {
        if (text == null) return new char[0];
        char[] chars = new char[text.length()];
        for (int i = 0; i < chars.length; i++) chars[i] = text.charAt(i);
        return chars;
    }
}
