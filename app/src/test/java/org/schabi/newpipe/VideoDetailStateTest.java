package org.schabi.newpipe;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.os.Bundle;

import com.evernote.android.state.StateSaver;

import org.junit.Test;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.fragments.detail.VideoDetailFragment;

import java.util.concurrent.atomic.AtomicBoolean;

/** Exercise the generated state adapter that Bridge uses when the popup outlives its host. */
public class VideoDetailStateTest {
    @Test
    @SuppressWarnings("deprecation") // Match the Bundle overloads used by Android State.
    public void detailRetainsStateDeclaredByItsParentFragments() {
        final AtomicBoolean loading = new AtomicBoolean(true);
        final ErrorInfo error = mock(ErrorInfo.class);
        final Bundle saved = mock(Bundle.class);
        when(saved.getSerializable(startsWith("wasLoading"))).thenReturn(loading);
        when(saved.getParcelable(startsWith("lastPanelError"))).thenReturn(error);
        when(saved.getBoolean(startsWith("useAsFrontPage"))).thenReturn(true);

        final Bundle next = restoreAndSave(saved);

        verify(next).putSerializable(startsWith("wasLoading"), same(loading));
        verify(next).putParcelable(startsWith("lastPanelError"), same(error));
        verify(next).putBoolean(startsWith("useAsFrontPage"), eq(true));
    }

    @Test
    public void oldDetailStateWithoutParentFieldsStartsIdle() {
        final Bundle next = restoreAndSave(mock(Bundle.class));

        verify(next).putSerializable(startsWith("wasLoading"),
                argThat(value -> value instanceof AtomicBoolean && !((AtomicBoolean) value).get()));
    }

    private static Bundle restoreAndSave(final Bundle saved) {
        final BaseFragment detail = mock(VideoDetailFragment.class, CALLS_REAL_METHODS);
        StateSaver.restoreInstanceState(detail, saved);
        detail.onRestoreInstanceState(saved);
        final Bundle next = mock(Bundle.class);
        StateSaver.saveInstanceState(detail, next);
        return next;
    }
}
