package com.cosmos.unreddit.ui.mediaviewer

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.util.Log
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.request.CachePolicy
import coil.size.Precision
import coil.size.Scale
import com.cosmos.unreddit.data.model.GalleryMedia
import com.cosmos.unreddit.databinding.ItemImageBinding
import com.cosmos.unreddit.databinding.ItemVideoBinding
import com.cosmos.unreddit.util.ExoPlayerHelper
import com.cosmos.unreddit.util.LinkUtil
import com.cosmos.unreddit.util.extension.asBoolean
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.SimpleExoPlayer
import com.google.android.exoplayer2.Tracks
import com.google.android.exoplayer2.source.MergingMediaSource
import com.google.android.exoplayer2.upstream.HttpDataSource
import com.google.android.exoplayer2.video.VideoSize
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.net.HttpURLConnection

class MediaViewerAdapter(
    context: Context,
    var muteVideo: Boolean,
    private val onMediaClick: () -> Unit,
    private val showControls: (Boolean) -> Unit,
    private val hasAudio: (Boolean) -> Unit,
    private val onRetry: () -> Unit,
    private val onRedlibChallenge: (String) -> Unit,
    private val onImageOrientationChanged: (Int, Boolean?) -> Unit,
    private val onVideoOrientationChanged: (Int, Boolean?) -> Unit,
    okHttpClient: OkHttpClient
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val TAG = "MediaViewer"

    private val media: MutableList<GalleryMedia> = mutableListOf()

    private val players: MutableList<Player> = mutableListOf()

    private val exoPlayerHelper by lazy { ExoPlayerHelper(context, okHttpClient) }

    /** Player whose redlib HLS load failed on a bot challenge; retried after verification. */
    private var pendingChallengeRetry: Player? = null

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)

        return when (viewType) {
            GalleryMedia.Type.IMAGE.value -> ImageViewHolder(
                ItemImageBinding.inflate(inflater, parent, false)
            )

            GalleryMedia.Type.VIDEO.value -> VideoViewHolder(
                ItemVideoBinding.inflate(inflater, parent, false)
            )

            else -> throw IllegalArgumentException("Unknown type $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (getItemViewType(position)) {
            GalleryMedia.Type.IMAGE.value -> (holder as ImageViewHolder).bind(media[position])
            GalleryMedia.Type.VIDEO.value -> (holder as VideoViewHolder).bind(media[position])
        }
    }

    override fun getItemCount(): Int {
        return media.size
    }

    override fun getItemViewType(position: Int): Int {
        return when (media[position].type) {
            GalleryMedia.Type.IMAGE -> GalleryMedia.Type.IMAGE.value
            GalleryMedia.Type.VIDEO -> GalleryMedia.Type.VIDEO.value
            GalleryMedia.Type.AUDIO -> GalleryMedia.Type.AUDIO.value
        }
    }

    fun getItem(position: Int): GalleryMedia? {
        return media.getOrNull(position)
    }

    fun submitData(images: List<GalleryMedia>) {
        this.media.clear()
        this.media.addAll(images)
        notifyDataSetChanged()
    }

    fun clear() {
        for (player in players) {
            player.release()
        }
        players.clear()
        pendingChallengeRetry = null
        exoPlayerHelper.clearCache()
    }

    /**
     * Retries the redlib HLS player that failed on a bot challenge, after the user
     * completed the inline verification and the fresh clearance cookie is available.
     */
    fun retryPendingRedlib() {
        pendingChallengeRetry?.let { player ->
            Log.d(TAG, "Verification finished; retrying redlib HLS playback")
            pendingChallengeRetry = null
            player.prepare()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    inner class ImageViewHolder(
        private val binding: ItemImageBinding
    ) : RecyclerView.ViewHolder(binding.root), View.OnTouchListener {

        init {
            binding.image.run {
                setOnTouchListener(this@ImageViewHolder)
                setOnClickListener { onMediaClick.invoke() }
            }
        }

        fun bind(image: GalleryMedia) {
            loadImage(image)
            binding.infoRetry.setActionClickListener { loadImage(image) }
        }

        private fun loadImage(image: GalleryMedia) {
            binding.image.load(image.url) {
                crossfade(true)
                scale(Scale.FILL)
                precision(Precision.AUTOMATIC)
                memoryCachePolicy(CachePolicy.READ_ONLY)
                diskCachePolicy(CachePolicy.READ_ONLY)
                listener(
                    onStart = {
                        binding.run {
                            loadingCradle.isVisible = true
                            infoRetry.hide()
                        }
                    },
                    onCancel = {
                        binding.run {
                            loadingCradle.isVisible = false
                        }
                    },
                    onError = { _, _ ->
                        binding.run {
                            loadingCradle.isVisible = false
                            showControls.invoke(false)
                            infoRetry.show()
                        }
                    },
                    onSuccess = { _, result ->
                        binding.run {
                            loadingCradle.isVisible = false
                            showControls.invoke(true)
                        }
                        val drawable = result.drawable
                        if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
                            onImageOrientationChanged(
                                bindingAdapterPosition,
                                when {
                                    drawable.intrinsicWidth > drawable.intrinsicHeight -> true
                                    drawable.intrinsicWidth < drawable.intrinsicHeight -> false
                                    else -> null
                                }
                            )
                        }
                    }
                )
            }
        }

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            return if (
                event.pointerCount >= 2 ||
                view.canScrollHorizontally(1) &&
                binding.image.canScrollHorizontally(-1)
            ) {
                // Multi-touch event
                when (event.action) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        // Disallow RecyclerView to intercept touch events.
                        binding.image.parent.requestDisallowInterceptTouchEvent(true)
                        // Disable touch on view
                        false
                    }

                    MotionEvent.ACTION_UP -> {
                        // Allow RecyclerView to intercept touch events.
                        binding.image.parent.requestDisallowInterceptTouchEvent(false)
                        true
                    }

                    else -> true
                }
            } else {
                true
            }
        }
    }

    inner class VideoViewHolder(
        private val binding: ItemVideoBinding
    ) : RecyclerView.ViewHolder(binding.root), Player.Listener {

        private var currentUrl: String? = null
        private var currentSound: String? = null

        fun bind(video: GalleryMedia) {
            currentUrl = video.url
            currentSound = video.sound
            Log.d(TAG, "bind video: url=${video.url} sound=${video.sound}")
            val url = video.url.toHttpUrlOrNull()
            if (url == null) {
                // No usable video URL (e.g. a REDDIT_VIDEO with no stream).
                // Show the retry bar instead of a dead blank player.
                binding.infoRetry.show()
                binding.infoRetry.setActionClickListener(onRetry)
                return
            }

            // redlib HLS sits behind a Cloudflare/Anubis challenge bound to the browser
            // User-Agent + request headers + clearance cookie. Route the m3u8 playlist and
            // every segment through the app's browser-like OkHttp client via the OkHttp-backed
            // DataSource; non-Cloudflare hosts keep the default (cached) factory.
            val factory = if (url.host.contains("redlib", ignoreCase = true)) {
                exoPlayerHelper.redlibMediaSourceFactory
            } else {
                exoPlayerHelper.defaultMediaSourceFactory
            }

            if (url.host.contains("redgifs", ignoreCase = true)) {
                val requestProperties = url
                    .queryParameterNames
                    .associateWith { url.queryParameter(it) ?: "" }

                exoPlayerHelper.setRequestProperties(requestProperties)
            }

            val player = SimpleExoPlayer.Builder(binding.video.context)
                .setMediaSourceFactory(factory)
                .build()

            player.addListener(object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width <= 0 || videoSize.height <= 0) return

                    val aspectRatio = videoSize.width * videoSize.pixelWidthHeightRatio /
                            videoSize.height
                    val displayRatio = if (
                        videoSize.unappliedRotationDegrees == 90 ||
                        videoSize.unappliedRotationDegrees == 270
                    ) {
                        1f / aspectRatio
                    } else {
                        aspectRatio
                    }
                    onVideoOrientationChanged(
                        bindingAdapterPosition,
                        when {
                            displayRatio > 1f -> true
                            displayRatio < 1f -> false
                            else -> null
                        }
                    )
                }
            })

            val videoItem = exoPlayerHelper.getMediaItem(video.url)

            if (video.sound != null) {
                val videoSource = exoPlayerHelper.getMediaSource(videoItem, factory)
                val audioSource = exoPlayerHelper.getMediaSource(exoPlayerHelper.getMediaItem(video.sound), factory)
                val mergedSource = MergingMediaSource(videoSource, audioSource)

                player.setMediaSource(mergedSource)

                // Add special listener for Reddit videos with audio
                player.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        Log.e(
                            TAG,
                            "onPlayerError (merged). url=$currentUrl sound=$currentSound code=${error.errorCode} msg=${error.message}",
                            error
                        )
                        if (isErrorFromAudio(error)) {
                            // Retry without audio if an error is thrown
                            Log.d(TAG, "Audio-track error detected; retrying without audio")
                            player.setMediaItem(videoItem)
                            player.prepare()
                        } else {
                            handleChallenge(error, player)
                            binding.infoRetry.show()
                        }
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        initAudioVolume(tracks)
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            // Playback recovered (e.g. after the inline verification retry).
                            binding.infoRetry.hide()
                        }
                    }
                })
            } else {
                player.setMediaSource(exoPlayerHelper.getMediaSource(videoItem, factory))
                player.addListener(this)
            }

            player.apply {
                repeatMode = Player.REPEAT_MODE_ALL
                prepare()
                play()
            }

            players.add(player)

            binding.video.run {
                this.player = player
                setControllerVisibilityListener { controllerVisibility ->
                    showControls.invoke(controllerVisibility.asBoolean)
                }
            }

            binding.infoRetry.setActionClickListener { player.prepare() }
        }

        private fun isErrorFromAudio(error: PlaybackException): Boolean {
            if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                val cause = error.cause as? HttpDataSource.InvalidResponseCodeException
                cause?.dataSpec?.key?.let { link ->
                    Log.d(
                        TAG,
                        "IO_BAD_HTTP_STATUS link=$link responseCode=${cause.responseCode} isRedditSound=${
                            LinkUtil.isRedditSoundTrack(link)
                        }"
                    )
                    return (cause.responseCode == HttpURLConnection.HTTP_FORBIDDEN ||
                            cause.responseCode == HttpURLConnection.HTTP_NOT_FOUND) &&
                            LinkUtil.isRedditSoundTrack(link)
                }
            }
            return false
        }

        private fun initAudioVolume(tracks: Tracks) {
            if (hasAudio(tracks)) {
                muteAudio(muteVideo)
                hasAudio.invoke(true)
            } else {
                hasAudio.invoke(false)
            }
        }

        fun muteAudio(shouldMute: Boolean) {
            (binding.video.player as? SimpleExoPlayer)?.volume = if (shouldMute) 0F else 1F
        }

        private fun hasAudio(tracks: Tracks): Boolean {
            val groups = tracks.groups
            if (!groups.isEmpty()) {
                for (arrayIndex in 0 until groups.size) {
                    for (groupIndex in 0 until groups[arrayIndex].length) {
                        val sampleMimeType = groups[arrayIndex].getTrackFormat(groupIndex)
                            .sampleMimeType
                        if (sampleMimeType != null && sampleMimeType.contains("audio")) {
                            return true
                        }
                    }
                }
            }
            return false
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "onPlayerError (no-sound). url=$currentUrl code=${error.errorCode} msg=${error.message}", error)
            handleChallenge(error, checkNotNull(binding.video.player))
            binding.infoRetry.show()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                // Playback recovered (e.g. after the inline verification retry).
                binding.infoRetry.hide()
            }
        }

        /**
         * If the failing request was a redlib HLS URL rejected by the bot challenge
         * (403/429), open the inline verification flow for that instance and retry
         * playback once the user completes it.
         */
        private fun handleChallenge(error: PlaybackException, player: Player) {
            val cause = error.cause as? HttpDataSource.InvalidResponseCodeException
            val httpUrl = cause?.dataSpec?.uri?.toString()?.toHttpUrlOrNull()
            if (cause == null || httpUrl == null) return
            if (cause.responseCode != HttpURLConnection.HTTP_FORBIDDEN &&
                cause.responseCode != 429
            ) return
            if (!httpUrl.host.contains("redlib", ignoreCase = true)) return
            if (pendingChallengeRetry != null) return
            Log.d(TAG, "redlib HLS blocked by bot challenge; launching verification for ${httpUrl.host}")
            pendingChallengeRetry = player
            onRedlibChallenge(httpUrl.host)
        }

        override fun onTracksChanged(tracks: Tracks) {
            initAudioVolume(tracks)
        }
    }
}
