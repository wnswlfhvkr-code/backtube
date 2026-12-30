package org.schabi.newpipe.info_list.dialog;

import android.content.Context;
import android.view.View;

import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import org.schabi.newpipe.R;
import org.schabi.newpipe.download.DownloadDialog;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.ErrorUtil;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.fragments.detail.VideoDetailFragment;
import org.schabi.newpipe.util.SparseItemUtil;

import java.util.Objects;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/** Opens the existing offline selector for the stream selected in a long-press menu. */
final class OfflineSaveMenuAction implements View.OnAttachStateChangeListener {
    private static final String DIALOG_TAG = "offline_save";
    private final CompositeDisposable jobs = new CompositeDisposable();
    private final Fragment fragment;
    private final View view;
    private final String detailKey;

    private OfflineSaveMenuAction(final Fragment fragment, final View view) {
        this.fragment = fragment;
        this.view = view;
        detailKey = fragment instanceof VideoDetailFragment detail
                ? detail.getDetailSelectionKey() : null;
    }

    static void open(final Fragment fragment, final StreamInfoItem item) {
        final Context context = fragment.getContext();
        final View view = fragment.getView();
        if (!fragment.isAdded() || context == null || view == null) {
            return;
        }
        // A list keeps the same fragment and view when the user selects a different row.
        // Replace only the preparation on that screen, never an accepted download.
        if (view.getTag(R.id.offline_save_request) instanceof OfflineSaveMenuAction previous) {
            previous.cancel();
        }
        final OfflineSaveMenuAction request = new OfflineSaveMenuAction(fragment, view);
        view.setTag(R.id.offline_save_request, request);
        view.addOnAttachStateChangeListener(request);
        final Context app = context.getApplicationContext();
        request.jobs.add(SparseItemUtil.fetchStreamInfoAndSaveToDatabase(app,
                item.getServiceId(), item.getUrl(), info -> request.checkSaved(app, info),
                request::cancel));
    }

    private void checkSaved(final Context app, final StreamInfo info) {
        if (!ownsView()) {
            cancel();
            return;
        }
        jobs.add(Single.fromCallable(() -> DownloadDialog.allOfflineKindsSaved(app, info))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .doFinally(this::cancel)
                .subscribe(complete -> {
                    if (!ownsView()) {
                        return;
                    }
                    if (complete) {
                        DownloadDialog.showAlreadySavedToast(app, null);
                        return;
                    }
                    final FragmentManager manager = fragment.getChildFragmentManager();
                    if (!manager.isStateSaved() && manager.findFragmentByTag(DIALOG_TAG) == null) {
                        DownloadDialog.forOffline(fragment.requireContext(), info)
                                .showNow(manager, DIALOG_TAG);
                    }
                }, error -> {
                    final ErrorInfo details = new ErrorInfo(error, UserAction.DOWNLOAD_OPEN_DIALOG,
                            "Checking saved item", info);
                    if (ownsView()) {
                        ErrorUtil.showSnackbar(fragment.requireContext(), details);
                    } else {
                        ErrorUtil.createNotification(app, details);
                    }
                }));
    }

    private boolean ownsView() {
        return !jobs.isDisposed() && fragment.isAdded() && fragment.getView() == view
                && fragment.getContext() != null
                && (!(fragment instanceof VideoDetailFragment detail)
                || Objects.equals(detail.getDetailSelectionKey(), detailKey));
    }

    private void cancel() {
        if (jobs.isDisposed()) {
            return;
        }
        if (view.getTag(R.id.offline_save_request) == this) {
            view.setTag(R.id.offline_save_request, null);
        }
        view.removeOnAttachStateChangeListener(this);
        jobs.dispose();
    }

    @Override public void onViewDetachedFromWindow(final View detached) {
        cancel();
    }

    @Override public void onViewAttachedToWindow(final View attached) {
        // Reattaching a screen must not launch a previously cancelled selector.
    }
}
