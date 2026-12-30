package org.schabi.newpipe.offline;

import static org.junit.Assert.assertFalse;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.test.platform.app.InstrumentationRegistry;

final class OfflineShelfTestUi {
    private OfflineShelfTestUi() {
    }

    static void tapVisibleAction(final String label) {
        final Rect bounds = new Rect();
        final var instrumentation = InstrumentationRegistry.getInstrumentation();
        final long deadline = SystemClock.uptimeMillis() + 15_000;
        while (SystemClock.uptimeMillis() < deadline && bounds.isEmpty()) {
            final AccessibilityNodeInfo root = instrumentation.getUiAutomation()
                    .getRootInActiveWindow();
            if (root != null) {
                for (final AccessibilityNodeInfo node
                        : root.findAccessibilityNodeInfosByText(label)) {
                    if (node.isVisibleToUser() && node.getText() != null
                            && label.equalsIgnoreCase(node.getText().toString())) {
                        node.getBoundsInScreen(bounds);
                    }
                    node.recycle();
                }
                root.recycle();
            }
            if (bounds.isEmpty()) {
                SystemClock.sleep(50);
            }
        }
        assertFalse("action unavailable: " + label, bounds.isEmpty());
        final long now = SystemClock.uptimeMillis();
        for (final int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            final MotionEvent event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                    bounds.centerX(), bounds.centerY(), 0);
            instrumentation.sendPointerSync(event);
            event.recycle();
        }
    }
}
