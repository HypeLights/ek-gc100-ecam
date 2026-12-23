package com.ecam.gc100;

import android.content.Context;
import android.graphics.Typeface;
import android.util.Log;

/** Shared by the finder and standalone gallery. API 16 loads fonts from assets. */
final class UiType {
    private UiType() {}
    static Typeface body = Typeface.DEFAULT;
    static Typeface bold = Typeface.DEFAULT_BOLD;
    static Typeface heading = Typeface.DEFAULT_BOLD;
    private static boolean ready;

    static synchronized void init(Context context) {
        if (ready) return;
        body = load(context, "AtkinsonHyperlegible-Regular.ttf", body);
        bold = load(context, "AtkinsonHyperlegible-Bold.ttf", bold);
        heading = load(context, "Gotham-Medium.otf", bold);
        ready = true;
    }

    private static Typeface load(Context context, String file, Typeface fallback) {
        try {
            Typeface face = Typeface.createFromAsset(context.getAssets(), "fonts/" + file);
            Log.i("UiType", "Loaded " + file);
            return face;
        } catch (RuntimeException e) {
            Log.w("UiType", "Using fallback for " + file);
            return fallback;
        }
    }
}
