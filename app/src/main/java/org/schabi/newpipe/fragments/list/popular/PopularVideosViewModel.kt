package org.schabi.newpipe.fragments.list.popular

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okhttp3.Call

internal data class PopularState(
    val page: PopularPage? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val restricted: Boolean = false
)

internal class PopularVideosViewModel(private val calls: Call.Factory = PopularVideos.client) : ViewModel() {
    private val current = MutableLiveData<PopularState>()
    val state: LiveData<PopularState> = current
    private var active: Call? = null
    private var lastRequest: Instant? = null

    // The public feed cannot apply YouTube Restricted Mode. Do not request or retain it in that mode.
    fun restrict() {
        active?.cancel()
        active = null
        lastRequest = null
        current.value = PopularState(restricted = true)
    }

    fun load(force: Boolean) {
        if (active != null) return
        val now = Instant.now()
        if (!force && lastRequest?.isAfter(now.minus(Duration.ofHours(1))) == true) return
        val previous = current.value?.page?.takeIf { it.updatedAt.isAfter(now.minus(Duration.ofDays(3))) }
        val call = PopularVideos.newCall(calls)
        active = call
        lastRequest = now
        current.value = PopularState(page = previous, loading = true)
        viewModelScope.launch {
            val result = try {
                PopularState(page = runInterruptible(Dispatchers.IO) { PopularVideos.load(call) })
            } catch (_: IOException) {
                PopularState(page = previous, failed = true)
            }
            if (active === call) {
                active = null
                current.value = result
            }
        }
    }

    override fun onCleared() {
        active?.cancel()
        active = null
    }
}
