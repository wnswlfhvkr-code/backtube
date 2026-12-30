package org.schabi.newpipe.offline;

import android.app.Dialog;
import android.content.Context;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.Pair;
import android.view.View;
import android.view.Menu;
import android.view.MotionEvent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.widget.PopupMenu;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ItemTouchHelper;
import org.schabi.newpipe.download.MobileDataDownloadConfirmation;
import us.shandian.giga.get.DownloadMission;
import us.shandian.giga.service.DownloadManager;
import us.shandian.giga.service.DownloadManagerService;

import androidx.activity.result.ActivityResultLauncher;
import androidx.core.view.MenuItemCompat;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.ViewModelProvider;

import org.schabi.newpipe.R;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.PermissionHelper;
import org.schabi.newpipe.util.ThemeHelper;
import org.schabi.newpipe.player.playqueue.OfflinePlayQueue;
import org.schabi.newpipe.player.Player;
import org.schabi.newpipe.player.PlayerService;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/** A local shelf: no service scraping, account, network download or remote metadata lookup. */
public final class OfflineLibraryActivity extends AppCompatActivity {
    private enum PlaybackRequest { SINGLE, ALL, SELECTED, POPUP }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final CompositeDisposable reads = new CompositeDisposable();
    private OfflineImportState imports;
    private boolean importUiReady;
    private boolean pendingCapacityError;
    private static final String CAPACITY_DIALOG = "offline_capacity_dialog";
    private static final String STORAGE_LIMIT_DIALOG = "offline_storage_limit_dialog";
    private RecyclerView rows;
    private OfflineShelfAdapter adapter;
    private ItemTouchHelper touchHelper;
    private final OfflineShelfTouchDispatcher touchDispatcher = new OfflineShelfTouchDispatcher();
    private ScrollView empty;
    private boolean hasEntries;
    private Button deleteAll;
    private long displayedBytes;
    private boolean dragging;
    private RecyclerView.ViewHolder dragHolder;
    private int revision;
    private PlayerService playerService;
    private boolean playerBound;
    private final ServiceConnection playerConnection = new ServiceConnection() {
        @Override public void onServiceConnected(final ComponentName name, final IBinder binder) {
            playerService = ((PlayerService.LocalBinder) binder).getService();
            updateCurrentTrack();
        }

        @Override public void onServiceDisconnected(final ComponentName name) {
            playerService = null;
            updateCurrentTrack();
        }
    };
    private TextView summary;
    private TextView storageWarning;
    private TextView playableCount;
    private boolean compactShelf;
    private Button playAll;
    private Button selectSaved;
    private Button playSelected;
    private Button clearSelection;
    private Button manage;
    private TextView selectedCount;
    private LinearLayout selectionControls;
    private ScrollView settings;
    private final OfflineShelfSelection selection = new OfflineShelfSelection();
    private long playbackRequest;
    private boolean moving;
    private OfflineLibrary library;
    private boolean resumed;
    private boolean reading;
    private String rendered = "";
    private DownloadManager downloadManager;
    private boolean bound;
    private String pendingMobileConfirmationId;
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(final ComponentName name, final IBinder binder) {
            downloadManager = ((DownloadManagerService.DownloadManagerBinder) binder)
                    .getDownloadManager();
            downloadManager.activateOfflineQueue();
            refresh();
        }

        @Override public void onServiceDisconnected(final ComponentName name) {
            downloadManager = null;
        }
    };
    private final Runnable refresh = this::refresh;
    private final ActivityResultLauncher<String[]> picker = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    try {
                        getContentResolver().takePersistableUriPermission(uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (final SecurityException ignored) {
                        // The current grant still permits copying; retry may require reselection.
                    }
                    importFile(uri, "", "", 0, null);
                }
            });

    public static void open(final Context context) {
        context.startActivity(new Intent(context, OfflineLibraryActivity.class));
    }

    public static void importDownload(final Context context, final Uri uri, final String title,
                                      final String origin, final int serviceId, final String mime) {
        context.startActivity(new Intent(context, OfflineLibraryActivity.class)
                .setData(uri).putExtra("title", title).putExtra("origin", origin)
                .putExtra("service", serviceId).putExtra("mime", mime));
    }

    @Override protected void onCreate(@Nullable final Bundle savedInstanceState) {
        ThemeHelper.setTheme(this);
        super.onCreate(savedInstanceState);
        imports = new ViewModelProvider(this).get(OfflineImportState.class);
        imports.observe(this, ignored -> deliverImportResults());
        pendingCapacityError = savedInstanceState != null
                && savedInstanceState.getBoolean("offlinePendingCapacityError");
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final Toolbar toolbar = new Toolbar(this);
        toolbar.setTitle(R.string.offline_library);
        content.addView(toolbar);
        setContentView(content);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(view -> leaveShelf());
        addShelfControls(content, savedInstanceState);
        rows = new RecyclerView(this) {
            @Override public boolean dispatchTouchEvent(final MotionEvent event) {
                return touchDispatcher.dispatch(event, dragHolder != null,
                        OfflineLibraryActivity.this::cancelShelfDrag, super::dispatchTouchEvent);
            }
        };
        rows.setId(R.id.offline_saved_rows);
        rows.setLayoutManager(new LinearLayoutManager(this));
        adapter = new OfflineShelfAdapter(new OfflineShelfAdapter.Listener() {
            @Override public Runnable thumbnail(final OfflineStore.Entry entry,
                    final android.widget.ImageView target,
                    final java.util.function.BooleanSupplier current) {
                return library == null ? () -> { } : OfflineThumbnails.bind(
                        OfflineLibraryActivity.this, library.store(), entry, target, current);
            }

            @Override public void play(final OfflineStore.Entry entry) {
                playSaved(entry);
            }

            @Override public void select(final OfflineStore.Entry entry) {
                toggleSelection(entry);
            }

            @Override public void menu(final OfflineStore.Entry entry, final View anchor,
                                       final boolean movementOnly) {
                showItemMenu(entry, anchor, movementOnly);
            }

            @Override public void startDrag(final OfflineShelfAdapter.Holder holder) {
                if (resumed && !selection.isActive() && !moving && dragHolder == null
                        && adapter.beginDrag(holder)) {
                    dragging = true;
                    dragHolder = holder;
                    revision++;
                    playAll.setEnabled(false);
                    touchHelper.startDrag(holder);
                }
            }

            @Override public void move(final OfflineStore.Entry entry, final int offset) {
                if (!selection.isActive() && !moving && !dragging) {
                    commitMove(adapter.moveBy(entry.id, offset));
                }
            }

            @Override public OfflineShelfAdapter.RowDetails details(
                    final OfflineStore.Entry entry) {
                return rowDetails(entry);
            }
        });
        rows.setAdapter(adapter);
        content.addView(rows, new LinearLayout.LayoutParams(-1, 0, 1));
        touchHelper = createDragHelper();
        if (savedInstanceState != null) {
            selection.restore(savedInstanceState.getBoolean("offlineSelecting"),
                    savedInstanceState.getStringArrayList("offlineSelectedIds"));
        }
        updateSelectionControls();
        try {
            library = OfflineLibrary.get(this);
            bound = bindService(new Intent(this, DownloadManagerService.class), connection,
                    Context.BIND_AUTO_CREATE);
            if (savedInstanceState == null && getIntent().getData() != null) {
                importFile(getIntent().getData(), getIntent().getStringExtra("title"),
                        getIntent().getStringExtra("origin"),
                        getIntent().getIntExtra("service", 0),
                        getIntent().getStringExtra("mime"));
                getIntent().setData(null);
            }
        } catch (final IOException | SecurityException error) {
            showStorageWarning(error instanceof OfflineStore.UnreadableShelfException
                    ? R.string.offline_unreadable_shelf : R.string.offline_storage_error);
            manage.setEnabled(false);
            settings.setVisibility(View.GONE);
        }
    }

    private void addShelfControls(final LinearLayout content,
                                  @Nullable final Bundle savedInstanceState) {
        final var screen = getResources().getConfiguration();
        compactShelf = screen.screenWidthDp > screen.screenHeightDp && screen.screenHeightDp <= 420;
        final LinearLayout header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.setPadding(dp(compactShelf ? 8 : 16), 0, dp(8), 0);
        content.addView(header);
        playableCount = new TextView(this);
        playableCount.setId(R.id.offline_playable_count);
        header.addView(playableCount, new LinearLayout.LayoutParams(0, -2, 1));
        playAll = button(header, R.string.offline_play_all, () -> playSaved(null));
        playAll.setLayoutParams(compactShelf ? new LinearLayout.LayoutParams(0, -2, 1.5f)
                : new LinearLayout.LayoutParams(-2, -2));
        playAll.setId(R.id.offline_play_all);
        playAll.setEnabled(false);
        final LinearLayout shelfActions = compactShelf ? header : new LinearLayout(this);
        if (!compactShelf) {
            shelfActions.setOrientation(screen.screenWidthDp >= 480
                    ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            content.addView(shelfActions);
        }
        selectSaved = button(shelfActions, R.string.offline_select, this::enterSelection);
        selectSaved.setId(R.id.offline_select);
        addSelectionControls(content, compactShelf);
        addStorageControls(content, shelfActions, savedInstanceState);
        if (compactShelf) {
            shorten(selectSaved, R.string.offline_select_short);
            shorten(manage, R.string.offline_manage_short);
        }
    }

    private static void shorten(final Button button, final int label) {
        button.setContentDescription(button.getText());
        button.setText(label);
    }

    private void addStorageControls(final LinearLayout content, final LinearLayout shelfActions,
                                    @Nullable final Bundle savedInstanceState) {
        settings = new ScrollView(this);
        final LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(dp(16), 0, dp(16), dp(8));
        settings.addView(actions);
        settings.setVisibility(savedInstanceState != null
                && savedInstanceState.getBoolean("offlineManageExpanded")
                ? View.VISIBLE : View.GONE);
        manage = button(shelfActions, R.string.offline_manage, () -> {
            settings.setVisibility(settings.getVisibility() == View.VISIBLE
                    ? View.GONE : View.VISIBLE);
            updateEmptyShelf();
        });
        manage.setId(R.id.offline_manage);
        storageWarning = new TextView(this);
        storageWarning.setId(R.id.offline_storage_warning);
        storageWarning.setPadding(dp(16), dp(4), dp(16), dp(4));
        storageWarning.setVisibility(View.GONE);
        storageWarning.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(storageWarning);
        content.addView(settings);
        summary = new TextView(this);
        summary.setId(R.id.offline_storage_summary);
        summary.setPadding(0, dp(8), 0, dp(8));
        actions.addView(summary);
        button(actions, R.string.offline_storage_limit, this::showStorageLimitSetting)
                .setId(R.id.offline_storage_limit_button);
        final TextView orderHint = new TextView(this);
        orderHint.setText(R.string.offline_order_hint);
        actions.addView(orderHint);
        button(actions, R.string.offline_import, this::pickMedia);
        deleteAll = button(actions, R.string.offline_delete_all, () -> {
            if (!moving && !dragging) {
                confirmDelete(null);
            }
        });
        deleteAll.setId(R.id.offline_delete_all);
        deleteAll.setEnabled(false);
        empty = new ScrollView(this);
        empty.setVisibility(View.GONE);
        content.addView(empty);
        final LinearLayout introduction = new LinearLayout(this);
        introduction.setOrientation(LinearLayout.VERTICAL);
        empty.addView(introduction);
        final TextView hint = new TextView(this);
        hint.setText(R.string.offline_empty);
        hint.setPadding(dp(16), dp(16), dp(16), dp(16));
        introduction.addView(hint);
        button(introduction, R.string.offline_import, this::pickMedia)
                .setId(R.id.offline_empty_import);
    }

    private void addSelectionControls(final LinearLayout content, final boolean compact) {
        selectionControls = new LinearLayout(this);
        selectionControls.setOrientation(compact ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        selectionControls.setGravity(android.view.Gravity.CENTER_VERTICAL);
        selectionControls.setPadding(dp(16), 0, dp(compact ? 8 : 16), 0);
        selectedCount = new TextView(this);
        selectedCount.setId(R.id.offline_selected_count);
        selectionControls.addView(selectedCount, new LinearLayout.LayoutParams(
                compact ? -2 : -1, -2));
        playSelected = button(selectionControls, R.string.offline_play_selected,
                () -> playSelected(selection.snapshot()));
        playSelected.setId(R.id.offline_play_selected);
        final LinearLayout selectionActions = compact ? selectionControls : new LinearLayout(this);
        clearSelection = button(selectionActions, R.string.offline_clear_selection,
                this::clearSelection);
        clearSelection.setId(R.id.offline_clear_selection);
        button(selectionActions, R.string.cancel, this::cancelSelection)
                .setId(R.id.offline_cancel_selection);
        if (compact) {
            shorten(playSelected, R.string.play);
            shorten(clearSelection, R.string.offline_clear_selection_short);
        } else {
            selectionControls.addView(selectionActions);
        }
        content.addView(selectionControls);
    }

    private ItemTouchHelper createDragHelper() {
        return touchDispatcher.createHelper(new ItemTouchHelper.Callback() {
            @Override public int getMovementFlags(@NonNull final RecyclerView recyclerView,
                                                  @NonNull final RecyclerView.ViewHolder holder) {
                return makeMovementFlags(moving || selection.isActive()
                        ? 0 : ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
            }

            @Override public boolean isLongPressDragEnabled() {
                return false;
            }

            @Override public boolean isItemViewSwipeEnabled() {
                return false;
            }

            @Override public boolean onMove(@NonNull final RecyclerView recyclerView,
                                             @NonNull final RecyclerView.ViewHolder from,
                                             @NonNull final RecyclerView.ViewHolder to) {
                return dragging && adapter.moveDrag(from.getBindingAdapterPosition(),
                        to.getBindingAdapterPosition());
            }

            @Override public void onSwiped(@NonNull final RecyclerView.ViewHolder holder,
                                           final int direction) {
                // Swipe deletion is intentionally disabled; deletion requires the track menu.
            }

            @Override public void clearView(@NonNull final RecyclerView recyclerView,
                                            @NonNull final RecyclerView.ViewHolder holder) {
                super.clearView(recyclerView, holder);
                if (holder == dragHolder) {
                    touchDispatcher.onRecoveryFinished();
                    dragHolder = null;
                    if (dragging) {
                        dragging = false;
                        commitMove(adapter.finishDrag());
                    }
                }
            }
        });
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        touchHelper.attachToRecyclerView(rows);
        refresh();
    }

    @Override protected void onPause() {
        importUiReady = false;
        resumed = false;
        playbackRequest++;
        revision++;
        // ItemTouchHelper detach alone leaves its selected holder and auto-scroll runnable alive.
        final long now = SystemClock.uptimeMillis();
        final MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
        rows.dispatchTouchEvent(cancel);
        cancel.recycle();
        cancelShelfDrag();
        touchHelper.attachToRecyclerView(null);
        dragHolder = null;
        if (playerBound) {
            unbindService(playerConnection);
            playerBound = false;
            playerService = null;
        }
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(refresh);
        if (rows != null) {
            rows.setAdapter(null);
        }
        reads.dispose();
        if (bound) {
            unbindService(connection);
            bound = false;
        }
        super.onDestroy();
    }

    private void pickMedia() {
        picker.launch(new String[]{"audio/*", "video/*"});
    }

    private void updateEmptyShelf() {
        empty.setVisibility(!hasEntries
                && settings.getVisibility() != View.VISIBLE ? View.VISIBLE : View.GONE);
    }

    private void importFile(final Uri uri, @Nullable final String suppliedTitle,
                            @Nullable final String origin, final int serviceId,
                            @Nullable final String suppliedMime) {
        final Context application = getApplicationContext();
        final String fallbackTitle = getString(R.string.offline_saved_copy);
        imports.start(() -> {
            final OfflineLibrary target = OfflineLibrary.get(application);
            String title = suppliedTitle;
            if (title == null || title.isEmpty()) {
                title = fallbackTitle;
                try (Cursor cursor = application.getContentResolver().query(uri,
                        new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                        title = cursor.getString(0);
                    }
                }
            }
            final String mime = suppliedMime == null
                    ? application.getContentResolver().getType(uri) : suppliedMime;
            if (mime == null || !(mime.startsWith("audio/") || mime.startsWith("video/"))) {
                throw new IOException("Unsupported media");
            }
            try (AssetFileDescriptor source = application.getContentResolver()
                    .openAssetFileDescriptor(uri, "r")) {
                if (source != null) {
                    target.store().checkImportSize(source.getLength());
                }
            }
            return target.importUri(uri, title, origin == null ? "" : origin, serviceId, mime);
        });
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        importUiReady = true;
        deliverImportResults();
        showPendingCapacityError();
    }

    private void deliverImportResults() {
        if (!importUiReady || getSupportFragmentManager().isStateSaved()) {
            return;
        }
        OfflineImportState.Result result;
        while ((result = imports.peek()) != null) {
            if (result == OfflineImportState.Result.IMPORTED) {
                refresh();
            } else if (result == OfflineImportState.Result.STORAGE_FULL) {
                pendingCapacityError = true;
                showPendingCapacityError();
            } else {
                Toast.makeText(this, R.string.offline_storage_error, Toast.LENGTH_LONG).show();
            }
            imports.delivered();
        }
    }

    private void refresh() {
        handler.removeCallbacks(refresh);
        if (!resumed || library == null) {
            return;
        }
        updateCurrentTrack();
        if (!reading && !moving && !dragging) {
            reading = true;
            final int requestedRevision = revision;
            reads.add(Single.fromCallable(() -> {
                final OfflineStore store = library.store();
                synchronized (store) {
                    return Pair.create(store.list(), store.usedBytes());
                }
            })
                    .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                    .subscribe(snapshot -> {
                        reading = false;
                        if (resumed && requestedRevision == revision && !moving && !dragging) {
                            displayedBytes = snapshot.second;
                            render(snapshot.first);
                        }
                    }, error -> {
                        reading = false;
                        if (resumed && requestedRevision == revision) {
                            showStorageWarning(R.string.offline_storage_error);
                        }
                    }));
        }
        handler.postDelayed(refresh, 1000);
    }

    private void updateCurrentTrack() {
        // Bind only to an already running service, preserving playback and existing listeners.
        if (resumed && !playerBound) {
            playerBound = bindService(new Intent(this, PlayerService.class)
                    .setAction(PlayerService.BIND_PLAYER_HOLDER_ACTION), playerConnection, 0);
        }
        final Player player = playerService == null ? null : playerService.getPlayer();
        final String url = player == null ? null : player.getCurrentStreamInfo()
                .map(info -> info.getUrl()).orElse(null);
        if (!dragging && !moving) {
            adapter.setCurrentUrl(url);
        }
    }

    private void render(final List<OfflineStore.Entry> entries) {
        if (library.store().hasUnreadableSaves()) {
            showStorageWarning(R.string.offline_unreadable_saves);
        } else {
            storageWarning.setVisibility(View.GONE);
        }
        final int ready = (int) entries.stream()
                .filter(entry -> entry.state == OfflineStore.State.READY).count();
        playableCount.setText(getString(R.string.offline_playable_count, ready));
        playAll.setText(getString(R.string.offline_play_all_count, ready));
        playAll.setEnabled(ready > 0 && !moving && !dragging);
        if (selection.reconcile(entries)) {
            playbackRequest++;
        }
        hasEntries = !entries.isEmpty();
        updateSelectionControls();
        renderStorageSummary();
        deleteAll.setEnabled(hasEntries);
        updateEmptyShelf();
        final StringBuilder signature = new StringBuilder();
        for (final OfflineStore.Entry entry : entries) {
            final OfflineShelfAdapter.RowDetails details = rowDetails(entry);
            signature.append(entry.id).append('|').append(entry.title).append('|')
                    .append(entry.state).append('|').append(details.label).append('|')
                    .append(details.progress).append(';');
        }
        if (!signature.toString().equals(rendered) || adapter.getItemCount() != entries.size()) {
            rendered = signature.toString();
            adapter.setEntries(entries);
        }
    }

    private void showStorageWarning(final int message) {
        final String text = getString(message);
        if (!text.contentEquals(storageWarning.getText())) {
            storageWarning.setText(text);
        }
        storageWarning.setVisibility(View.VISIBLE);
    }

    private void renderStorageSummary() {
        summary.setText(displayedBytes > 0 && displayedBytes < OfflineStore.BYTES_PER_MB
                ? getString(R.string.offline_small_summary, formatSize(displayedBytes),
                        library.storageLimitMb())
                : getString(R.string.offline_summary,
                        displayedBytes / (double) OfflineStore.BYTES_PER_MB,
                        library.storageLimitMb()));
    }

    private String formatSize(final long bytes) {
        if (bytes < 1000) {
            return getString(R.string.offline_size_bytes, bytes);
        }
        if (bytes < OfflineStore.BYTES_PER_MB) {
            return getString(R.string.offline_size_kb, bytes / 1000);
        }
        return getString(R.string.offline_size, bytes / (double) OfflineStore.BYTES_PER_MB);
    }

    private void showStorageLimitSetting() {
        if (library != null && !getSupportFragmentManager().isStateSaved()
                && getSupportFragmentManager().findFragmentByTag(STORAGE_LIMIT_DIALOG) == null) {
            new StorageLimitDialog().showNow(getSupportFragmentManager(), STORAGE_LIMIT_DIALOG);
        }
    }

    /** Changes only the quota; existing files remain available above a lowered limit. */
    public static final class StorageLimitDialog extends DialogFragment {
        @NonNull
        @Override public Dialog onCreateDialog(@Nullable final Bundle savedInstanceState) {
            final OfflineLibraryActivity shelf = (OfflineLibraryActivity) requireActivity();
            final EditText input = new EditText(requireContext());
            input.setId(R.id.offline_storage_limit_input);
            // Keep pasted input intact so validation cannot turn "-1" into "1".
            input.setRawInputType(InputType.TYPE_CLASS_NUMBER);
            input.setSingleLine(true);
            input.setHint(R.string.offline_storage_limit_unit);
            input.setSelectAllOnFocus(true);
            final LinearLayout content = new LinearLayout(requireContext());
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(shelf.dp(24), shelf.dp(12), shelf.dp(24), shelf.dp(8));
            content.addView(input);
            final TextView explanation = new TextView(requireContext());
            explanation.setText(R.string.offline_storage_limit_explanation);
            content.addView(explanation);
            // Measuring a long explanation first can leave the editor with zero height.
            final ScrollView scroll = new ScrollView(requireContext());
            scroll.addView(content);
            if (shelf.library != null) {
                // No thousands separators in the editable value.
                input.setText(String.format(Locale.getDefault(), "%d",
                        shelf.library.storageLimitMb()));
            }
            return new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.offline_storage_limit_unit)
                    .setView(scroll)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.offline_storage_limit_save, null)
                    .create();
        }

        @Override public void onStart() {
            super.onStart();
            // Install validation in the same UI turn that creates the buttons. A deferred
            // onShow callback leaves the default auto-dismiss listener active for the first tap.
            final AlertDialog dialog = (AlertDialog) requireDialog();
            final EditText input = dialog.findViewById(R.id.offline_storage_limit_input);
            final OfflineLibraryActivity shelf = (OfflineLibraryActivity) requireActivity();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                final int megabytes;
                try {
                    megabytes = Integer.parseInt(input.getText().toString().trim());
                    if (megabytes <= 0) {
                        throw new NumberFormatException();
                    }
                } catch (final NumberFormatException invalid) {
                    input.setError(getString(R.string.offline_storage_limit_invalid));
                    return;
                }
                if (shelf.library != null) {
                    shelf.library.setStorageLimitMb(megabytes);
                    shelf.renderStorageSummary();
                }
                dismiss();
            });
        }
    }

    private OfflineShelfAdapter.RowDetails rowDetails(final OfflineStore.Entry entry) {
        final DownloadMission mission = downloadManager == null ? null
                : downloadManager.getOfflineMission(entry.id);
        int state = entry.storageFull
                ? R.string.offline_storage_full_title : stateText(entry.state);
        if (entry.state == OfflineStore.State.DOWNLOADING) {
            state = mission == null ? R.string.offline_recovery_wait
                    : OfflineDownloads.isStorageFull(mission) ? R.string.offline_storage_full_title
                    : mission.errCode != DownloadMission.ERROR_NOTHING ? R.string.offline_failed
                    : mission.running ? R.string.offline_downloading
                    : mission.enqueued && downloadManager.isMobileApprovalRequired(mission)
                    ? R.string.offline_mobile_confirm_wait
                    : mission.enqueued ? R.string.offline_network_wait
                    : R.string.offline_interrupted;
        }
        int progress = -1;
        if (entry.state == OfflineStore.State.IMPORTING
                || entry.state == OfflineStore.State.DOWNLOADING && mission != null
                && mission.running && mission.errCode == DownloadMission.ERROR_NOTHING) {
            final long total = mission == null ? 0 : mission.getLength();
            progress = total <= 0 ? -2 : (int) Math.min(100, 100.0 * mission.done / total);
        }
        final String kind = getString(entry.state == OfflineStore.State.READY
                ? OfflineThumbnailFiles.playLabel(entry)
                : OfflineThumbnailFiles.isVideo(entry)
                ? R.string.offline_video_copy : R.string.offline_audio_copy);
        final String size = entry.bytes > 0 ? " · " + formatSize(entry.bytes) : "";
        final String visible = entry.state == OfflineStore.State.READY
                ? kind : getString(compactState(state));
        return new OfflineShelfAdapter.RowDetails(visible + size,
                kind + " · " + getString(state) + size, progress);
    }

    private static int compactState(final int state) {
        if (state == R.string.offline_failed) {
            return R.string.offline_failed_short;
        } else if (state == R.string.offline_interrupted) {
            return R.string.offline_interrupted_short;
        } else if (state == R.string.offline_recovery_wait) {
            return R.string.offline_recovery_short;
        } else if (state == R.string.offline_mobile_confirm_wait) {
            return R.string.offline_mobile_short;
        }
        return state;
    }

    private void showItemMenu(final OfflineStore.Entry entry, final View anchor,
                              final boolean movementOnly) {
        if (selection.isActive() || moving || dragging || library == null) {
            return;
        }
        final PopupMenu menu = new PopupMenu(this, anchor);
        final int position = adapter.positionOf(entry.id);
        if (!movementOnly && entry.state == OfflineStore.State.READY) {
            menu.getMenu().add(Menu.NONE, R.id.action_switch_popup, 0, R.string.popup_player);
        }
        if (position > 0) {
            menu.getMenu().add(Menu.NONE, R.id.offline_move_up, 0, R.string.offline_move_up);
        }
        if (position >= 0 && position + 1 < adapter.getItemCount()) {
            menu.getMenu().add(Menu.NONE, R.id.offline_move_down, 1, R.string.offline_move_down);
        }
        final DownloadMission mission = downloadManager == null ? null
                : downloadManager.getOfflineMission(entry.id);
        if (!movementOnly) {
            if (entry.state == OfflineStore.State.IMPORTING
                    || mission != null && mission.running) {
                menu.getMenu().add(Menu.NONE, R.id.offline_pause, 2, R.string.pause);
            } else if (mission != null || entry.state != OfflineStore.State.READY
                    && entry.state != OfflineStore.State.DOWNLOADING
                    && !"giga".equals(entry.source) && !library.isCopying(entry.id)) {
                menu.getMenu().add(Menu.NONE, R.id.offline_retry, 2, R.string.retry);
            }
            MenuItemCompat.setContentDescription(menu.getMenu()
                    .add(Menu.NONE, R.id.offline_delete, 3, R.string.delete),
                    getString(R.string.offline_delete_description, entry.title));
        }
        menu.setOnMenuItemClickListener(item -> {
            if (selection.isActive() || moving || dragging) {
                return false;
            }
            final int id = item.getItemId();
            if (id == R.id.action_switch_popup) {
                requestSavedItem(entry, PlaybackRequest.POPUP);
            } else if (id == R.id.offline_move_up || id == R.id.offline_move_down) {
                commitMove(adapter.moveBy(entry.id, id == R.id.offline_move_up ? -1 : 1));
            } else if (id == R.id.offline_delete) {
                confirmDelete(entry);
            } else if (mission != null && downloadManager != null) {
                if (id == R.id.offline_pause) {
                    pendingMobileConfirmationId = null;
                    downloadManager.pauseMission(mission);
                } else if (mission.isFinished()) {
                    // All bytes are local. Register them on the I/O scheduler without requiring
                    // mobile approval or waiting for connectivity.
                    final DownloadManager manager = downloadManager;
                    change(() -> {
                        if (manager.getOfflineMission(entry.id) != mission) {
                            return;
                        }
                        manager.resumeMission(mission);
                        if (OfflineDownloads.isStorageFull(mission)) {
                            throw new OfflineStore.StorageFullException();
                        }
                        if (mission.errCode != DownloadMission.ERROR_NOTHING) {
                            throw new IOException("Cannot finish offline save", mission.errObject);
                        }
                    });
                    return true;
                } else {
                    if (entry.id.equals(pendingMobileConfirmationId)) {
                        return true;
                    }
                    pendingMobileConfirmationId = entry.id;
                    MobileDataDownloadConfirmation.request(this, approved -> {
                        if (!entry.id.equals(pendingMobileConfirmationId)) {
                            return;
                        }
                        pendingMobileConfirmationId = null;
                        if (isFinishing() || isDestroyed() || downloadManager == null
                                || downloadManager.getOfflineMission(entry.id) != mission) {
                            return;
                        }
                        if (approved) {
                            downloadManager.approveMobileDataAndResume(mission);
                        } else {
                            downloadManager.resumeMission(mission);
                        }
                        rendered = "";
                        refresh();
                    }, () -> pendingMobileConfirmationId = null);
                }
                rendered = "";
                refresh();
            } else if (id == R.id.offline_pause) {
                change(() -> library.store().interrupt(entry.id));
            } else if (id == R.id.offline_retry) {
                change(() -> library.retry(entry.id));
            }
            return true;
        });
        if (menu.getMenu().size() > 0) {
            menu.show();
        }
    }

    private void cancelShelfDrag() {
        if (dragging) {
            dragging = false;
            revision++;
            adapter.cancelDrag();
            rendered = "";
            refresh();
        }
    }

    private void enterSelection() {
        if (!resumed || library == null || moving || dragging || dragHolder != null) {
            return;
        }
        playbackRequest++;
        selection.enter();
        settings.setVisibility(View.GONE);
        updateSelectionControls();
    }

    private void toggleSelection(final OfflineStore.Entry entry) {
        playbackRequest++;
        selection.toggle(entry);
        updateSelectionControls();
    }

    private void clearSelection() {
        playbackRequest++;
        selection.clear();
        updateSelectionControls();
    }

    private boolean cancelSelection() {
        playbackRequest++;
        if (!selection.isActive()) {
            return false;
        }
        selection.cancel();
        updateSelectionControls();
        return true;
    }

    private void updateSelectionControls() {
        final boolean selecting = selection.isActive();
        final int count = selection.snapshot().size();
        selectionControls.setVisibility(selecting ? View.VISIBLE : View.GONE);
        final int playbackControls = hasEntries && !selecting ? View.VISIBLE : View.GONE;
        selectSaved.setVisibility(playbackControls);
        selectSaved.setEnabled(playAll.isEnabled() && !moving && !dragging && dragHolder == null);
        playAll.setVisibility(playbackControls);
        // Play all already shows the number of ready items in the single-row layout.
        playableCount.setVisibility(compactShelf ? View.GONE : playbackControls);
        manage.setVisibility(selecting ? View.GONE : View.VISIBLE);
        manage.setEnabled(!selecting);
        selectedCount.setText(getString(R.string.offline_selected_count, count));
        playSelected.setEnabled(selecting && count > 0 && !moving && !dragging);
        clearSelection.setEnabled(count > 0);
        adapter.setSelection(selecting, selection.snapshot());
    }

    private void leaveShelf() {
        if (!cancelSelection()) {
            finish();
        }
    }

    @Override public void onBackPressed() {
        if (!cancelSelection()) {
            super.onBackPressed();
        }
    }

    @Override protected void onSaveInstanceState(@NonNull final Bundle state) {
        state.putBoolean("offlinePendingCapacityError", pendingCapacityError);
        state.putBoolean("offlineManageExpanded", settings.getVisibility() == View.VISIBLE);
        state.putBoolean("offlineSelecting", selection.isActive());
        state.putStringArrayList("offlineSelectedIds", new ArrayList<>(selection.snapshot()));
        super.onSaveInstanceState(state);
    }

    private void playSaved(@Nullable final OfflineStore.Entry selected) {
        if (selection.isActive()) {
            return;
        }
        if (selected == null) {
            requestSavedQueue(() -> library.queueAll(), PlaybackRequest.ALL);
        } else {
            requestSavedItem(selected, PlaybackRequest.SINGLE);
        }
    }

    private void requestSavedItem(final OfflineStore.Entry selected, final PlaybackRequest mode) {
        requestSavedQueue(() -> {
            final OfflineStore.Entry current = library.store().get(selected.id);
            if (current == null || current.state != OfflineStore.State.READY) {
                throw new IOException("Saved item unavailable");
            }
            return library.queue(current);
        }, mode);
    }

    private void playSelected(final List<String> ids) {
        // Own the request before scheduling; later row taps cannot mutate this snapshot.
        final List<String> requested = new ArrayList<>(ids);
        if (requested.isEmpty()) {
            return;
        }
        requestSavedQueue(() -> library.queueSelected(requested), PlaybackRequest.SELECTED);
    }

    private void requestSavedQueue(final Callable<OfflinePlayQueue> build,
                                   final PlaybackRequest mode) {
        if (!resumed || library == null || moving || dragging || dragHolder != null) {
            return;
        }
        final long request = ++playbackRequest;
        reads.add(Single.fromCallable(build)
                .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(queue -> {
                    if (resumed && request == playbackRequest) {
                        if (mode == PlaybackRequest.SELECTED && !queue.isEmpty()) {
                            cancelSelection();
                        }
                        if (mode == PlaybackRequest.POPUP && !queue.isEmpty()) {
                            openPopup(queue);
                        } else {
                            startSavedQueue(queue, mode == PlaybackRequest.SINGLE);
                        }
                    }
                }, error -> {
                    if (resumed && request == playbackRequest) {
                        showError(error);
                    }
                }));
    }

    private void startSavedQueue(final OfflinePlayQueue queue, final boolean individual) {
        if (queue.isEmpty()) {
            Toast.makeText(this, R.string.offline_no_playable, Toast.LENGTH_SHORT).show();
            return;
        }
        if (OfflineLibrary.isVideoQueue(queue)) {
            NavigationHelper.playOnMainPlayer((android.content.Context) this, queue, false);
        } else {
            NavigationHelper.playOnBackgroundPlayer(this, queue, true, null, !individual);
            NavigationHelper.openPlayQueue(this);
        }
    }

    private void openPopup(final OfflinePlayQueue requested) {
        final Player player = playerService == null ? null : playerService.getPlayer();
        final var current = player == null ? null : player.getPlayQueue();
        if (current != null && current.getItem() != null
                && requested.getItem().getUrl().equals(current.getItem().getUrl())) {
            if (PermissionHelper.isPopupEnabledElseAsk(this)) {
                player.setRecovery();
                NavigationHelper.playOnPopupPlayer(this, current, true, player);
            }
        } else {
            NavigationHelper.playOnPopupPlayer(this, requested, false);
        }
    }

    private void commitMove(@Nullable final OfflineShelfOrder.Move move) {
        if (move == null || !resumed) {
            adapter.cancelDrag();
            rendered = "";
            refresh();
            return;
        }
        moving = true;
        revision++;
        playAll.setEnabled(false);
        adapter.setInteractionEnabled(false);
        reads.add(Single.fromCallable(() -> move.commit(library.store()))
                .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(entries -> {
                    adapter.completeMove(entries);
                    moving = false;
                    adapter.setInteractionEnabled(true);
                    rendered = "";
                    render(entries);
                    for (int i = 0; i < entries.size(); i++) {
                        if (entries.get(i).id.equals(move.id)) {
                            rows.announceForAccessibility(getString(R.string.offline_moved,
                                    entries.get(i).title, i + 1));
                            break;
                        }
                    }
                    refresh();
                }, error -> {
                    adapter.cancelDrag();
                    moving = false;
                    adapter.setInteractionEnabled(true);
                    rendered = "";
                    refresh();
                    showError(error);
                }));
    }

    private static int stateText(final OfflineStore.State state) {
        switch (state) {
            case READY: return R.string.offline_ready;
            case IMPORTING: return R.string.offline_copying;
            case INTERRUPTED: return R.string.offline_interrupted;
            default: return R.string.offline_failed;
        }
    }

    private void confirmDelete(@Nullable final OfflineStore.Entry entry) {
        // A download or import may arrive while the dialog is visible. Only the items the
        // user saw when opening it belong to this confirmation.
        final List<OfflineStore.Entry> targets = entry == null
                ? adapter.snapshot() : List.of(entry);
        if (targets.isEmpty()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(entry == null
                        ? getResources().getQuantityString(R.plurals.offline_delete_all_title,
                                targets.size(), targets.size())
                        : getString(R.string.offline_delete_title))
                .setMessage(R.string.offline_delete_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(entry == null ? R.string.offline_delete_all : R.string.delete,
                        (dialog, which) -> change(() -> {
                    for (final OfflineStore.Entry item : targets) {
                        deleteItem(item);
                    }
                })).show();
    }

    private void deleteItem(final OfflineStore.Entry entry) throws IOException {
        if ("giga".equals(entry.source) && downloadManager == null) {
            throw new IOException("Download service is reconnecting");
        }
        final DownloadMission mission = downloadManager == null ? null
                : downloadManager.getOfflineMission(entry.id);
        if (mission != null) {
            if (mission.isPsRunning()) {
                throw new IOException("Wait for media processing to finish before deleting");
            }
            downloadManager.pauseMission(mission);
            downloadManager.deleteMission(mission, true);
        }
        library.store().delete(entry.id);
        OfflineSaveNotifications.clearFailure(this, entry.id);
    }

    private void change(final LocalAction action) {
        reads.add(Single.fromCallable(() -> {
            action.run();
            return true;
        }).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(done -> refresh(), this::showError));
    }

    private void showError(final Throwable error) {
        if (error instanceof OfflineStore.StorageFullException) {
            pendingCapacityError = true;
            showPendingCapacityError();
        } else {
            Toast.makeText(this, R.string.offline_storage_error, Toast.LENGTH_LONG).show();
        }
    }

    private void showPendingCapacityError() {
        if (!pendingCapacityError || !importUiReady || isFinishing()
                || getSupportFragmentManager().isStateSaved()) {
            return;
        }
        if (getSupportFragmentManager().findFragmentByTag(CAPACITY_DIALOG) == null) {
            new CapacityDialog().showNow(getSupportFragmentManager(), CAPACITY_DIALOG);
        }
        pendingCapacityError = false;
    }

    /** Fragment-owned capacity feedback survives Activity recreation. */
    public static final class CapacityDialog extends DialogFragment {
        @NonNull
        @Override public Dialog onCreateDialog(@Nullable final Bundle savedInstanceState) {
            return new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.offline_storage_full_title)
                    .setMessage(R.string.offline_storage_full)
                    .setNeutralButton(R.string.offline_storage_limit, (dialog, which) ->
                            ((OfflineLibraryActivity) requireActivity()).showStorageLimitSetting())
                    .setPositiveButton(android.R.string.ok, null).create();
        }
    }

    private int dp(final int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private Button button(final LinearLayout parent, final int text, final Runnable action) {
        final Button button = new Button(this);
        button.setText(text);
        button.setMinHeight(dp(48));
        button.setMinWidth(dp(48));
        button.setOnClickListener(view -> action.run());
        final boolean horizontal = parent.getOrientation() == LinearLayout.HORIZONTAL;
        parent.addView(button, new LinearLayout.LayoutParams(horizontal ? 0 : -1,
                -2, horizontal ? 1 : 0));
        return button;
    }

    private interface LocalAction {
        void run() throws IOException;
    }
}
