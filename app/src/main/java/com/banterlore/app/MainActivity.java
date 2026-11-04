package com.banterlore.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.firebase.messaging.FirebaseMessaging;
import com.onesignal.OneSignal;
import com.onesignal.debug.LogLevel;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity {

    private WebView webView;
    private FrameLayout splashContainer;
    private ImageView splashLogo;
    private boolean isPageLoaded = false;
    private boolean isMinTimePassed = false;

    private ValueCallback<Uri[]> filePathCallback;
    private String currentFcmToken;
    private PermissionRequest pendingPermissionRequest;

    private static final String ONESIGNAL_APP_ID = "35729855-d12e-4bc4-8379-35c349332907";
    private static final int FILE_CHOOSER_REQUEST_CODE = 1001;
    private static final int PERMISSION_REQUEST_CODE = 1002;
    private static final int NOTIFICATION_PERMISSION_REQUEST_CODE = 100;
    private static final long MIN_SPLASH_DURATION_MS = 4500; // Enforces 4.5s animation

    private void showOfflinePage() {
        webView.loadUrl("file:///android_asset/offline.html");
    }

    private void showNotificationPrompt() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                new AlertDialog.Builder(this)
                        .setTitle("Enable Notifications 🔔")
                        .setMessage("Allow BanterLore to send you updates, reminders, and important app alerts.")
                        .setPositiveButton("Allow", (dialog, which) -> requestNotificationPermission())
                        .setNegativeButton("Not Now", null)
                        .show();
            }
        }
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ActivityCompat.requestPermissions(
                    this,
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATION_PERMISSION_REQUEST_CODE
            );
        }
    }

    private void fetchFcmToken() {
        FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
            if (task.isSuccessful() && task.getResult() != null) {
                currentFcmToken = task.getResult();
                injectFcmTokenToWeb();
            }
        });
    }

    private void injectFcmTokenToWeb() {
        if (currentFcmToken != null && webView != null) {
            String js = "(async function() {" +
                    "  try {" +
                    "    const fcmToken = '" + currentFcmToken + "';" +
                    "    localStorage.setItem('banterlore_fcm_token', fcmToken);" +
                    "    let authKey = Object.keys(localStorage).find(k => k.includes('auth-token') || k.startsWith('sb-'));" +
                    "    if (!authKey) return;" +
                    "    let authData = JSON.parse(localStorage.getItem(authKey));" +
                    "    let uid = authData?.user?.id || authData?.currentSession?.user?.id;" +
                    "    let token = authData?.access_token || authData?.currentSession?.access_token;" +
                    "    if (!uid || !token) return;" +
                    "    if (window.AndroidBridge && window.AndroidBridge.loginOneSignal) {" +
                    "      window.AndroidBridge.loginOneSignal(uid);" +
                    "    }" +
                    "    let metaKey = document.querySelector('meta[name=\"supabase-anon-key\"]')?.getAttribute('content');" +
                    "    let supabaseUrl = window.__SUPABASE_URL__ || document.querySelector('meta[name=\"supabase-url\"]')?.getAttribute('content');" +
                    "    if (window.supabase && window.supabase.from) {" +
                    "      await window.supabase.from('fcm_tokens').upsert({" +
                    "        user_id: uid," +
                    "        token: fcmToken," +
                    "        device_info: 'Android Native App (WebView)'," +
                    "        updated_at: new Date().toISOString()" +
                    "      }, { onConflict: 'token' });" +
                    "    } else {" +
                    "      let endpoint = (supabaseUrl ? supabaseUrl : '') + '/rest/v1/fcm_tokens';" +
                    "      fetch(endpoint, {" +
                    "        method: 'POST'," +
                    "        headers: {" +
                    "          'Content-Type': 'application/json'," +
                    "          'Authorization': 'Bearer ' + token," +
                    "          'apikey': metaKey || token," +
                    "          'Prefer': 'resolution=merge-duplicates'" +
                    "        }," +
                    "        body: JSON.stringify({" +
                    "          user_id: uid," +
                    "          token: fcmToken," +
                    "          device_info: 'Android Native App (WebView)'," +
                    "          updated_at: new Date().toISOString()" +
                    "        })" +
                    "      }).catch(() => {});" +
                    "    }" +
                    "  } catch(e) {}" +
                    "})();";
            webView.post(() -> webView.evaluateJavascript(js, null));
        }
    }

    private void tryDismissSplash() {
        if (isPageLoaded && isMinTimePassed && splashContainer.getVisibility() == View.VISIBLE) {
            splashLogo.clearAnimation();
            splashContainer.animate()
                    .alpha(0f)
                    .setDuration(500)
                    .withEndAction(() -> splashContainer.setVisibility(View.GONE))
                    .start();
        }
    }

    public class WebAppInterface {
        @JavascriptInterface
        public String getFcmToken() {
            return currentFcmToken;
        }

        @JavascriptInterface
        public void loginOneSignal(String userId) {
            if (userId != null && !userId.trim().isEmpty()) {
                OneSignal.login(userId);
            }
        }

        @JavascriptInterface
        public void logoutOneSignal() {
            OneSignal.logout();
        }

        @JavascriptInterface
        public void openExternalBrowser(String url) {
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                // Explicitly target Chrome to ensure access to saved Google accounts
                intent.setPackage("com.android.chrome");
                startActivity(intent);
            } catch (Exception e) {
                // Fallback to any default browser if Chrome is missing
                try {
                    Intent fallbackIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    fallbackIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(fallbackIntent);
                } catch (Exception ignored) {}
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // Automatically push content below the system status bar and notches
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, windowInsets) -> {
            int topInset = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars()).top;
            v.setPadding(0, topInset, 0, 0);
            return windowInsets;
        });

        OneSignal.getDebug().setLogLevel(LogLevel.VERBOSE);
        OneSignal.initWithContext(this, ONESIGNAL_APP_ID);

        // Completely disabled OneSignal native click listener intent routing to stop Custom Tabs / Chrome from stealing focus
        // OneSignal.getNotifications().addClickListener(event -> {});

        NotificationHelper.createNotificationChannel(this);
        showNotificationPrompt();
        ReminderScheduler.scheduleTenHourReminder(this);
        fetchFcmToken();

        webView = findViewById(R.id.webView);
        splashContainer = findViewById(R.id.splashContainer);
        splashLogo = findViewById(R.id.splashLogo);

        // Run the animated splash
        Animation introAnim = AnimationUtils.loadAnimation(this, R.anim.splash_intro);
        splashLogo.startAnimation(introAnim);

        // Force duration delay before allowing the app to show
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            isMinTimePassed = true;
            tryDismissSplash();
        }, MIN_SPLASH_DURATION_MS);

        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);

        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setAllowFileAccess(true);
        webView.getSettings().setAllowContentAccess(true);
        webView.getSettings().setMediaPlaybackRequiresUserGesture(false);
        webView.getSettings().setDatabaseEnabled(true);

        webView.addJavascriptInterface(new WebAppInterface(), "AndroidBridge");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                // Aggressively capture any URL matching the banterlore domain and load it inside the WebView natively
                if (url.contains("banterlore.app")) {
                    view.loadUrl(url);
                    return true;
                }
                // External domains (like Google Auth) will be pushed to the native Chrome browser
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    startActivity(intent);
                } catch (Exception e) {}
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                // No spinner is used
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                isPageLoaded = true;
                tryDismissSplash();
                injectFcmTokenToWeb();

                String bridgeJs = "(function() {" +
                        "  try {" +
                        "    let authKey = Object.keys(localStorage).find(k => k.includes('auth-token') || k.startsWith('sb-'));" +
                        "    if (authKey) {" +
                        "      let authData = JSON.parse(localStorage.getItem(authKey));" +
                        "      let uid = authData?.user?.id || authData?.currentSession?.user?.id;" +
                        "      if (uid && window.AndroidBridge && window.AndroidBridge.loginOneSignal) {" +
                        "        window.AndroidBridge.loginOneSignal(uid);" +
                        "      }" +
                        "    }" +
                        "  } catch(e) {}" +
                        "})();";
                webView.evaluateJavascript(bridgeJs, null);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    isPageLoaded = true;
                    tryDismissSplash();
                    showOfflinePage();
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            private View mCustomView;
            private CustomViewCallback mCustomViewCallback;

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (mCustomView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                mCustomView = view;
                mCustomViewCallback = callback;

                // Hide system UI for immersive video fullscreen experience
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                );

                FrameLayout decor = (FrameLayout) getWindow().getDecorView();
                decor.addView(mCustomView, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                ));
                webView.setVisibility(View.GONE);
            }

            @Override
            public void onHideCustomView() {
                if (mCustomView == null) return;

                getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
                FrameLayout decor = (FrameLayout) getWindow().getDecorView();
                decor.removeView(mCustomView);
                mCustomView = null;
                webView.setVisibility(View.VISIBLE);

                if (mCustomViewCallback != null) {
                    mCustomViewCallback.onCustomViewHidden();
                }
            }

            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                if (MainActivity.this.filePathCallback != null) {
                    MainActivity.this.filePathCallback.onReceiveValue(null);
                }
                MainActivity.this.filePathCallback = filePathCallback;

                Intent intent = (fileChooserParams != null) ? fileChooserParams.createIntent() : new Intent(Intent.ACTION_GET_CONTENT);
                if (intent == null) {
                    intent = new Intent(Intent.ACTION_GET_CONTENT);
                }
                intent.setType("*/*");
                intent.addCategory(Intent.CATEGORY_OPENABLE);

                if (fileChooserParams != null && fileChooserParams.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }

                Intent chooser = Intent.createChooser(intent, "Select File or Media");
                try {
                    startActivityForResult(chooser, FILE_CHOOSER_REQUEST_CODE);
                    return true;
                } catch (Exception e) {
                    MainActivity.this.filePathCallback = null;
                    return false;
                }
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                if (request == null) return;

                List<String> requestedResources = new ArrayList<>();
                for (String r : request.getResources()) {
                    requestedResources.add(r);
                }

                List<String> permissionsToRequest = new ArrayList<>();
                if (requestedResources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) &&
                        ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    permissionsToRequest.add(Manifest.permission.CAMERA);
                }

                if (requestedResources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) &&
                        ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    permissionsToRequest.add(Manifest.permission.RECORD_AUDIO);
                }

                if (!permissionsToRequest.isEmpty()) {
                    pendingPermissionRequest = request;
                    ActivityCompat.requestPermissions(
                            MainActivity.this,
                            permissionsToRequest.toArray(new String[0]),
                            PERMISSION_REQUEST_CODE
                    );
                } else {
                    request.grant(request.getResources());
                }
            }
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack();
                } else {
                    finish();
                }
            }
        });

        // LOAD URL LOGIC: Check if opened via push notification or deep link
        Intent intent = getIntent();
        if (intent != null && intent.getData() != null) {
            handleIncomingIntent(intent);
        } else {
            webView.loadUrl("https://www.banterlore.app/");
        }
    }

    // NEW: Intercept incoming deep links while the app is already open
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent); // Update the activity intent
        handleIncomingIntent(intent);
    }

    // NEW: Route the Auth redirect or Web App Link straight into the WebView
    private void handleIncomingIntent(Intent intent) {
        if (intent != null && intent.getData() != null) {
            Uri uri = intent.getData();

            // Handle Supabase OAuth redirect: banterlore://auth-callback#access_token=...
            if ("banterlore".equals(uri.getScheme())) {
                String fragment = uri.getFragment() != null ? uri.getFragment() : "";
                if (webView != null) {
                    // Inject the token hash back into your production domain to complete login
                    webView.loadUrl("https://www.banterlore.app/#" + fragment);
                }
            } else {
                // Handle standard HTTPS domain links (App Links / Notifications)
                if (webView != null) {
                    webView.loadUrl(uri.toString());
                }
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQUEST_CODE) {
            List<Uri> uris = new ArrayList<>();
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int count = data.getClipData().getItemCount();
                    for (int i = 0; i < count; i++) {
                        uris.add(data.getClipData().getItemAt(i).getUri());
                    }
                } else if (data.getData() != null) {
                    uris.add(data.getData());
                }
            }
            if (filePathCallback != null) {
                filePathCallback.onReceiveValue(!uris.isEmpty() ? uris.toArray(new Uri[0]) : null);
                filePathCallback = null;
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQUEST_CODE) {
            List<String> resourcesToGrant = new ArrayList<>();
            for (int i = 0; i < permissions.length; i++) {
                if (i < grantResults.length && grantResults[i] == PackageManager.PERMISSION_GRANTED) {
                    if (Manifest.permission.CAMERA.equals(permissions[i])) {
                        resourcesToGrant.add(PermissionRequest.RESOURCE_VIDEO_CAPTURE);
                    }
                    if (Manifest.permission.RECORD_AUDIO.equals(permissions[i])) {
                        resourcesToGrant.add(PermissionRequest.RESOURCE_AUDIO_CAPTURE);
                    }
                }
            }
            if (pendingPermissionRequest != null) {
                if (!resourcesToGrant.isEmpty()) {
                    pendingPermissionRequest.grant(resourcesToGrant.toArray(new String[0]));
                } else {
                    pendingPermissionRequest.deny();
                }
                pendingPermissionRequest = null;
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        ReminderScheduler.scheduleTenHourReminder(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ReminderScheduler.scheduleTenHourReminder(this);
    }
}