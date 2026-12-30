package org.schabi.newpipe.util;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Html;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AlertDialog;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentActivity;

import org.schabi.newpipe.App;
import org.schabi.newpipe.R;
import org.schabi.newpipe.settings.NewPipeSettings;

public final class PermissionHelper {
    public static final int POST_NOTIFICATIONS_REQUEST_CODE = 779;
    public static final int DOWNLOAD_DIALOG_REQUEST_CODE = 778;
    public static final int DOWNLOADS_REQUEST_CODE = 777;
    private static final String POPUP_PERMISSION = "popup_permission";

    private PermissionHelper() { }

    public static boolean checkStoragePermissions(final Activity activity, final int requestCode) {
        if (NewPipeSettings.useStorageAccessFramework(activity)) {
            return true; // Storage permissions are not needed for SAF
        }

        if (!checkReadStoragePermissions(activity, requestCode)) {
            return false;
        }
        return checkWriteStoragePermissions(activity, requestCode);
    }

    public static boolean checkReadStoragePermissions(final Activity activity,
                                                      final int requestCode) {
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(activity,
                    new String[]{
                            Manifest.permission.READ_EXTERNAL_STORAGE,
                            Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    requestCode);

            return false;
        }
        return true;
    }


    public static boolean checkWriteStoragePermissions(final Activity activity,
                                                       final int requestCode) {
        // Here, thisActivity is the current activity
        if (ContextCompat.checkSelfPermission(activity,
                Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {

            // Should we show an explanation?
            /*if (ActivityCompat.shouldShowRequestPermissionRationale(activity,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE)) {

                // Show an explanation to the user *asynchronously* -- don't block
                // this thread waiting for the user's response! After the user
                // sees the explanation, try again to request the permission.
            } else {*/

            // No explanation needed, we can request the permission.
            ActivityCompat.requestPermissions(activity,
                    new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, requestCode);

            // PERMISSION_WRITE_STORAGE is an
            // app-defined int constant. The callback method gets the
            // result of the request.
            /*}*/
            return false;
        }
        return true;
    }

    public static boolean checkPostNotificationsPermission(final Activity activity,
                                                           final int requestCode) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(activity,
                Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            if (!App.getInstance().getNotificationsRequested()) {
                ActivityCompat.requestPermissions(activity,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS}, requestCode);
                App.getInstance().setNotificationsRequested();
                return false;
            }
        }
        return true;
    }

    /**
     * Check overlay access. Before Android 11 the system can open the app-specific page
     * directly. On newer devices, explain which app to select from the system list.
     * @param context the screen requesting popup playback
     * @return whether the app can already display a popup
     */
    public static boolean checkSystemAlertWindowPermission(final Context context) {
        if (Settings.canDrawOverlays(context)) {
            return true;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            final Intent settings = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + context.getPackageName()));
            settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(settings);
            } catch (final ActivityNotFoundException ignored) {
                // Overlay settings are unavailable on some devices.
            }
        } else if (context instanceof FragmentActivity host
                && !host.isFinishing() && !host.isDestroyed()) {
            final var manager = host.getSupportFragmentManager();
            if (!manager.isStateSaved() && !isPopupExplanationVisible(host)) {
                new PopupPermissionDialog().showNow(manager, POPUP_PERMISSION);
            }
        }
        return false;
    }

    public static boolean isPopupExplanationVisible(final Context context) {
        return context instanceof FragmentActivity host
                && host.getSupportFragmentManager().findFragmentByTag(POPUP_PERMISSION) != null;
    }

    public static boolean isPopupEnabledElseAsk(final Context context) {
        final boolean allowed = checkSystemAlertWindowPermission(context);
        if (!allowed && !isPopupExplanationVisible(context)) {
            Toast.makeText(context, R.string.msg_popup_permission, Toast.LENGTH_LONG).show();
        }
        return allowed;
    }

    /** Keep the explanation attached to its screen across rotation. */
    @RequiresApi(Build.VERSION_CODES.R)
    public static final class PopupPermissionDialog extends DialogFragment {
        @NonNull
        @Override
        public Dialog onCreateDialog(@Nullable final Bundle state) {
            final Context context = requireContext();
            final String appName = context.getApplicationInfo()
                    .loadLabel(context.getPackageManager()).toString();
            final String permission =
                    getString(R.string.permission_display_over_apps_permission_name);
            final String message = getString(R.string.permission_display_over_apps_message,
                    "<i>" + Html.escapeHtml(appName) + "</i>",
                    "<i>" + Html.escapeHtml(permission) + "</i>");
            return new AlertDialog.Builder(context)
                    .setTitle(R.string.permission_display_over_apps)
                    .setMessage(Html.fromHtml(message, Html.FROM_HTML_MODE_COMPACT))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.settings, (dialog, which) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
                        } catch (final ActivityNotFoundException ignored) {
                            Toast.makeText(context, R.string.msg_popup_permission,
                                    Toast.LENGTH_LONG).show();
                        }
                    }).create();
        }
    }
}
