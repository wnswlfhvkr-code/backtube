package org.schabi.newpipe.fragments.list.popular

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView.Adapter.StateRestorationPolicy
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.function.Supplier
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.PopularVideosHeaderBinding
import org.schabi.newpipe.fragments.list.BaseListFragment

class PopularVideosFragment : BaseListFragment<Unit, Unit>() {
    private val model: PopularVideosViewModel by viewModels()
    private val timestamp = DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(ZoneOffset.ofHours(9))

    init {
        setUseDefaultStateSaving(false)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_kiosk, container, false)
    }

    override fun doInitialLoadLogic() {
        // The pager creates adjacent screens in advance. Wait for onResume before going online.
        if (restricted()) model.restrict()
        infoListAdapter.stateRestorationPolicy = StateRestorationPolicy.PREVENT
        model.state.observe(viewLifecycleOwner) { state ->
            val videos = state.page?.videos.orEmpty()
            if (infoListAdapter.itemsList != videos) {
                infoListAdapter.clearStreamItemList()
                infoListAdapter.addInfoItemList(videos)
            }
            if (!state.loading || videos.isNotEmpty()) {
                infoListAdapter.stateRestorationPolicy = StateRestorationPolicy.ALLOW
            }
        }
    }

    override fun onResume() {
        super.onResume()
        setTitle(getString(R.string.popular_videos))
        startLoading(false)
    }

    private fun restricted() = PreferenceManager.getDefaultSharedPreferences(requireContext())
        .getBoolean(getString(R.string.youtube_restricted_mode_enabled), false)

    override fun startLoading(forceLoad: Boolean) {
        if (restricted()) model.restrict() else model.load(forceLoad)
    }

    override fun getListHeaderSupplier() = Supplier<View> {
        val header = PopularVideosHeaderBinding.inflate(layoutInflater, itemsList, false)
        header.popularRefresh.setOnClickListener { reloadContent() }
        header.popularRetry.setOnClickListener { reloadContent() }
        model.state.observe(viewLifecycleOwner) { state -> render(header, state) }
        header.root
    }

    private fun render(header: PopularVideosHeaderBinding, state: PopularState) = with(header) {
        val page = state.page
        val provider = getString(R.string.popular_provider)
        popularProvider.text = if (page == null) {
            provider
        } else {
            getString(R.string.popular_updated, provider, timestamp.format(page.updatedAt))
        }
        val message = when {
            state.restricted -> R.string.popular_restricted
            state.loading -> null
            state.failed && !page?.videos.isNullOrEmpty() -> R.string.popular_retained
            state.failed -> R.string.popular_unavailable
            page == null || page.videos.isEmpty() -> R.string.popular_empty
            page.partial -> R.string.popular_partial
            else -> null
        }
        popularProgress.isVisible = state.loading
        popularMessage.isVisible = message != null
        if (message != null) popularMessage.setText(message)
        popularRetry.isVisible = message != null && !state.restricted
        popularRefresh.isVisible = message == null && !state.loading
    }

    override fun onDestroyView() {
        itemsList.adapter = null
        infoListAdapter.setHeaderSupplier(null)
        super.onDestroyView()
    }

    override fun loadMoreItems() = Unit

    override fun hasMoreItems() = false
}
