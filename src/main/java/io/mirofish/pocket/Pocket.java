package io.mirofish.pocket;

import android.app.Activity;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.webkit.*;
import android.widget.FrameLayout;

public class Pocket extends Activity {
    static final long STEADY = 10000;
    static long rebuilt = -STEADY;
    private Documents documents;
    private WebView page;
    /** The page is gone and has to be built again once the user is back. */
    private boolean lost;
    /** Whether the user can see the app, which decides if a result needs a notification. */
    static volatile boolean foreground;

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        if (lost) rebuild();
    }

    @Override protected void onPause() {
        foreground = false;
        super.onPause();
    }

    /** A page that goes away again right after starting over would only keep doing so. */
    private void rebuild() {
        long now = SystemClock.elapsedRealtime();
        boolean again = now - rebuilt < STEADY;
        rebuilt = now;
        if (again) finish();
        else recreate();
    }

    // Legacy back events on API 26–32. Newer Android uses the dispatcher below.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() {
        navigateBack();
    }

    private void navigateBack() {
        page.evaluateJavascript("typeof window.pocketBack === 'function' && window.pocketBack()", result -> {
            if (!"true".equals(result)) finish();
        });
    }

    @Override public Object onRetainNonConfigurationInstance() {
        return documents;
    }

    @Override protected void onActivityResult(int request, int result, android.content.Intent data) {
        super.onActivityResult(request, result, data);
        if (request == Documents.READ || request == Documents.WRITE)
            documents.result(request, result == RESULT_OK ? data : null);
    }

    private static boolean needsSoftwareRendering(PackageInfo provider) {
        if (provider == null || provider.versionName == null) return false;
        try {
            int major = Integer.parseInt(provider.versionName.split("[.]", 2)[0]);
            return major <= 74;
        } catch (NumberFormatException unknownVersion) {
            return false;
        }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Trust.load(this);
        FrameLayout frame = new FrameLayout(this);
        frame.setFitsSystemWindows(true);
        page = new WebView(this);
        // Legacy WebViews can lay out the document but composite a blank surface.
        if (needsSoftwareRendering(WebView.getCurrentWebViewPackage())) {
            page.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        }
        frame.addView(page);
        setContentView(frame);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::navigateBack);
        }
        page.getSettings().setJavaScriptEnabled(true);
        page.getSettings().setDomStorageEnabled(true);
        page.getSettings().setBlockNetworkLoads(true);
        page.getSettings().setAllowContentAccess(false);
        page.getSettings().setAllowFileAccess(false);
        page.addJavascriptInterface(new ModelClient(page), "PocketModel");
        page.addJavascriptInterface(new Studio(page), "PocketStudio");
        page.addJavascriptInterface(new SimulationService.Control(this), "PocketTask");
        page.addJavascriptInterface(new Vault(getApplicationContext()), "PocketVault");
        documents = (Documents) getLastNonConfigurationInstance();
        if (documents == null) documents = new Documents();
        documents.attach(this, page);
        page.addJavascriptInterface(documents, "PocketFiles");
        page.setWebChromeClient(new WebChromeClient());
        page.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }

            @Override public void onPageFinished(WebView view, String url) {
                documents.ready(view, true);
            }

            /** The system ends the page's own process when memory is short. Unhandled, that ends the simulation too. */
            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                documents.ready(view, false);
                frame.removeView(page);
                page.destroy();
                lost = true;
                if (foreground) rebuild();
                return true;
            }
        });
        page.loadUrl("file:///android_asset/index.html");
    }
}
