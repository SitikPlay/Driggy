package com.bytedance.tux.badge;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.FrameLayout;

public class TuxAlertBadgeLayout extends FrameLayout {

    public TuxAlertBadgeLayout(Context context) {
        super(context);
    }

    public TuxAlertBadgeLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public TuxAlertBadgeLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setBadgeBackgroundColor(int color) {}

    public void setBadgeContentColor(int color) {}
}
