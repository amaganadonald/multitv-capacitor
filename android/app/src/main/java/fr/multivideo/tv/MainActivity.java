package fr.multivideo.tv;

import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.WebViewListener;

public class MainActivity extends BridgeActivity {

    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(TilesPlugin.class);
        bridgeBuilder.addWebViewListener(
            new WebViewListener() {
                @Override
                public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    TilesPlugin tiles = TilesPlugin.current();
                    if (tiles != null) tiles.recoverFromCrash();
                    return tiles != null;
                }
            }
        );
        super.onCreate(savedInstanceState);
        // L'écran de veille ne doit pas couper les vidéos.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** La télécommande passe d'abord par le plugin (pointeur, Retour, Lecture/Pause). */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        TilesPlugin tiles = TilesPlugin.current();
        if (tiles != null && tiles.handleKey(event)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /** Souris de l'émulateur, télécommande à pointeur ou écran tactile. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        TilesPlugin tiles = TilesPlugin.current();
        if (tiles != null && tiles.handleTouch(event)) {
            return true;
        }
        return super.dispatchTouchEvent(event);
    }
}
