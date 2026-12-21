package io.mirofish.pocket;

import android.app.Activity;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.view.View;
import android.webkit.*;
import android.widget.FrameLayout;

public class Pocket extends Activity {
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
        FrameLayout frame = new FrameLayout(this);
        frame.setFitsSystemWindows(true);
        WebView page = new WebView(this);
        // Legacy WebViews can lay out the document but composite a blank surface.
        if (needsSoftwareRendering(WebView.getCurrentWebViewPackage())) {
            page.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        }
        frame.addView(page);
        setContentView(frame);
        page.getSettings().setJavaScriptEnabled(true);
        page.getSettings().setDomStorageEnabled(true);
        page.getSettings().setBlockNetworkLoads(true);
        page.getSettings().setAllowContentAccess(false);
        page.getSettings().setAllowFileAccess(false);
        page.addJavascriptInterface(new ModelClient(page), "PocketModel");
        page.setWebChromeClient(new WebChromeClient());
        page.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }
        });
        page.loadUrl("file:///android_asset/index.html");
    }
}
