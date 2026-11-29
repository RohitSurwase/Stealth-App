package com.cosmos.unreddit.ui.mediaviewer

import android.Manifest
import android.content.pm.ActivityInfo
import android.os.Build
import android.util.Log
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.cosmos.unreddit.R
import com.cosmos.unreddit.di.NetworkModule.TedditOkHttp
import com.cosmos.unreddit.data.model.GalleryMedia
import com.cosmos.unreddit.data.model.MediaType
import com.cosmos.unreddit.data.model.Resource
import com.cosmos.unreddit.data.worker.MediaDownloadWorker
import com.cosmos.unreddit.databinding.FragmentMediaViewerBinding
import com.cosmos.unreddit.ui.common.FullscreenBottomSheetFragment
import com.cosmos.unreddit.ui.redditsource.RedlibVerificationActivity
import com.cosmos.unreddit.util.extension.betterSmoothScrollToPosition
import com.cosmos.unreddit.util.extension.getRecyclerView
import com.cosmos.unreddit.util.extension.isPermissionGranted
import com.cosmos.unreddit.util.extension.launchRepeat
import com.cosmos.unreddit.util.extension.parcelableArrayList
import com.cosmos.unreddit.util.extension.serializable
import com.cosmos.unreddit.util.extension.showWithAlpha
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import okhttp3.OkHttpClient
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

@AndroidEntryPoint
class MediaViewerFragment : FullscreenBottomSheetFragment() {

    private var _binding: FragmentMediaViewerBinding? = null
    private val binding get() = _binding!!

    private val viewerViewModel: MediaViewerViewModel by viewModels()

    private val args: MediaViewerFragmentArgs by navArgs()

    // Flag to check if fragment was open from FragmentManager or Navigation
    private var isLegacyNavigation: Boolean = false

    private var originalRequestedOrientation: Int? = null
    private var autoRotateImageEnabled: Boolean = false
    private var autoRotateVideoEnabled: Boolean = true
    private val mediaLandscapeByPage: MutableMap<Int, Boolean> = mutableMapOf()

    private lateinit var mediaAdapter: MediaViewerAdapter
    private lateinit var thumbnailAdapter: MediaViewerThumbnailAdapter

    @Inject
    @TedditOkHttp
    lateinit var teditOkHttpClient: OkHttpClient

    private val requestStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            downloadMedia()
        } else {
            Snackbar.make(
                binding.root,
                R.string.snackbar_permission_storage_denied_message,
                Snackbar.LENGTH_SHORT
            ).show()
        }
    }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // Download media regardless of the result
        downloadMedia()
    }

    /**
     * Inline verification for a redlib instance whose HLS video was blocked by the
     * bot challenge. Once completed, the fresh clearance cookie is used to retry
     * the paused playback.
     */
    private val redlibVerificationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        android.webkit.CookieManager.getInstance().flush()
        mediaAdapter.retryPendingRedlib()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState?.containsKey(KEY_ORIGINAL_REQUESTED_ORIENTATION) == true) {
            originalRequestedOrientation =
                savedInstanceState.getInt(KEY_ORIGINAL_REQUESTED_ORIENTATION)
        }
        handleArguments()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMediaViewerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        behavior?.skipCollapsed = true

        showSystemBars(false)

        applyInsets()

        initRecyclerView()
        initViewPager()
        bindViewModel()
        binding.run {
            buttonDownload.setOnClickListener { requestMediaDownload() }
            infoRetry.setActionClickListener { retry() }
        }
    }

    private fun applyInsets() {
        val infoRetryTopMargin =
            (binding.infoRetry.layoutParams as ViewGroup.MarginLayoutParams).topMargin
        val controlsTopMargin =
            (binding.controls.layoutParams as ViewGroup.MarginLayoutParams).topMargin
        val pageCounterTopMargin =
            (binding.pageCounter.layoutParams as ViewGroup.MarginLayoutParams).topMargin

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val cutoutTop = windowInsets.displayCutout?.safeInsetTop ?: 0
            binding.run {
                infoRetry.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    topMargin = infoRetryTopMargin + cutoutTop
                }

                controls.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    topMargin = controlsTopMargin + cutoutTop
                }

                pageCounter.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    topMargin = pageCounterTopMargin + cutoutTop
                }
            }

            windowInsets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun bindViewModel() {
        launchRepeat(Lifecycle.State.STARTED) {
            launch {
                viewerViewModel.media.collect {
                    binding.loadingCradle.isVisible = it is Resource.Loading
                    when (it) {
                        is Resource.Success -> bindMedia(it.data)
                        is Resource.Error -> handleError(it.code)
                        is Resource.Loading -> {
                            // ignore
                        }
                    }
                }
            }

            launch {
                viewerViewModel.selectedPage.collect {
                    binding.listThumbnails.betterSmoothScrollToPosition(it)
                    thumbnailAdapter.selectItem(it)
                    binding.textPageCurrent.text = it.plus(1).toString()
                }
            }

            launch {
                viewerViewModel.isAutoRotateImage.collect { enabled ->
                    autoRotateImageEnabled = enabled
                    updateMediaOrientation()
                }
            }

            launch {
                viewerViewModel.isAutoRotateVideo.collect { enabled ->
                    autoRotateVideoEnabled = enabled
                    updateMediaOrientation()
                }
            }
        }
    }

    private fun initRecyclerView() {
        thumbnailAdapter = MediaViewerThumbnailAdapter(this::onThumbnailClick)
        binding.listThumbnails.apply {
            layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
            adapter = thumbnailAdapter
        }
    }

    private fun initViewPager() {
        val muteVideo = runBlocking { viewerViewModel.isVideoMuted.first() }

        mediaAdapter = MediaViewerAdapter(
            requireContext(),
            muteVideo,
            onMediaClick = {
                viewerViewModel.hideControls = !viewerViewModel.hideControls
                showControls(!binding.controls.isVisible)
            },
            showControls = { show ->
                if (!show || !viewerViewModel.hideControls) {
                    showControls(show)
                }
            },
            hasAudio = {
                binding.buttonMute.isVisible = it
            },
            onRetry = { retry() },
            onRedlibChallenge = { instance ->
                redlibVerificationLauncher.launch(
                    RedlibVerificationActivity.intent(requireContext(), instance)
                )
            },
            onImageOrientationChanged = ::setMediaOrientation,
            onVideoOrientationChanged = ::setVideoOrientation,
            okHttpClient = teditOkHttpClient
        )

        binding.buttonMute.run {
            isChecked = muteVideo
            setOnCheckedChangeListener { _, isMuted -> muteAudio(isMuted) }
        }

        binding.viewPager.apply {
            adapter = mediaAdapter
            getRecyclerView()?.overScrollMode = RecyclerView.OVER_SCROLL_NEVER
            getRecyclerView()?.isNestedScrollingEnabled = false
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    super.onPageSelected(position)
                    viewerViewModel.setSelectedPage(position)
                    updateMediaOrientation()
                }
            })
        }
    }

    private fun onThumbnailClick(position: Int) {
        binding.viewPager.currentItem = position
    }

    private fun handleArguments() {
        if (args.images != null) {
            viewerViewModel.setMedia(args.images!!.toList())
        } else if (args.link != null && args.type != MediaType.NO_MEDIA) {
            viewerViewModel.loadMedia(args.link!!, args.type, permalink = args.permalink)
        } else {
            arguments?.let { bundle ->
                if (bundle.containsKey(BUNDLE_KEY_IMAGES)) {
                    val images = bundle.parcelableArrayList<GalleryMedia>(BUNDLE_KEY_IMAGES)
                    if (images != null) {
                        viewerViewModel.setMedia(images.toList())
                    }
                } else if (bundle.containsKey(BUNDLE_KEY_LINK)) {
                    val link = bundle.getString(BUNDLE_KEY_LINK, "")
                    val type = bundle.serializable(BUNDLE_KEY_TYPE) ?: MediaType.LINK
                    viewerViewModel.loadMedia(
                        link,
                        type,
                        permalink = bundle.getString(BUNDLE_KEY_PERMALINK)
                    )
                }
                isLegacyNavigation = true
            }
        }
    }

    private fun bindMedia(media: List<GalleryMedia>) {
        if (media.size > 1) {
            thumbnailAdapter.submitData(media)
            binding.textPageCount.text = media.size.toString()
        }
        mediaLandscapeByPage.clear()
        mediaAdapter.submitData(media)
        updateMediaOrientation()
    }

    private fun muteAudio(shouldMute: Boolean) {
        val currentItemPosition = viewerViewModel.selectedPage.value
        val videoViewHolder = binding.viewPager
            .getRecyclerView()
            ?.findViewHolderForAdapterPosition(currentItemPosition)
                as? MediaViewerAdapter.VideoViewHolder

        videoViewHolder?.muteAudio(shouldMute)

        mediaAdapter.muteVideo = shouldMute

        viewerViewModel.setMuted(shouldMute)
    }

    private fun requestMediaDownload() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestNotificationPermission()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // No need to request storage permission on Android 10+
            downloadMedia()
        } else {
            requestStoragePermission()
        }
    }

    private fun requestStoragePermission() {
        when {
            isPermissionGranted(Manifest.permission.WRITE_EXTERNAL_STORAGE) -> {
                downloadMedia()
            }

            shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE) -> {
                Snackbar.make(
                    binding.root,
                    R.string.snackbar_permission_storage_request_message,
                    Snackbar.LENGTH_INDEFINITE
                ).setAction(R.string.ok) {
                    requestStoragePermissionLauncher
                        .launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }.show()
            }

            else -> {
                requestStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun requestNotificationPermission() {
        if (!isPermissionGranted(Manifest.permission.POST_NOTIFICATIONS) ||
            shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            downloadMedia()
        }
    }

    private fun downloadMedia() {
        val page = viewerViewModel.selectedPage.value

        val media = mediaAdapter.getItem(page)
        media?.let {
            MediaDownloadWorker.enqueueWork(
                requireContext().applicationContext,
                it.url,
                it.type,
                it.sound
            )

            Toast.makeText(
                requireContext(),
                R.string.toast_download_started,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun handleError(code: Int?) {
        Log.e(TAG, "handleError code=$code link=${args.link ?: arguments?.getString(BUNDLE_KEY_LINK)}")
        when (code) {
            403, 404 -> showNotFoundDialog()
            else -> showRetryBar()
        }
    }

    private fun retry() {
        Log.e(TAG, "retry link=${args.link ?: arguments?.getString(BUNDLE_KEY_LINK)} type=${args.type}")
        if (args.link != null) {
            viewerViewModel.loadMedia(args.link!!, args.type, true, args.permalink)
        } else {
            val link = arguments?.getString(BUNDLE_KEY_LINK)
            val type = arguments?.serializable<MediaType>(BUNDLE_KEY_TYPE)
            if (link != null && type != null) {
                viewerViewModel.loadMedia(
                    link,
                    type,
                    true,
                    arguments?.getString(BUNDLE_KEY_PERMALINK)
                )
            }
        }
    }

    private fun showRetryBar() {
        if (!binding.infoRetry.isVisible) {
            binding.infoRetry.show()
        }
    }

    private fun showNotFoundDialog() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.dialog_media_not_found_title)
            .setMessage(R.string.dialog_media_not_found_body)
            .setPositiveButton(R.string.dialog_ok) { _, _ -> dismiss() }
            .setCancelable(false)
            .show()
    }

    private fun showSystemBars(show: Boolean) {
        dialog?.window?.let { window ->
            val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)

            windowInsetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

            if (show) {
                windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
            } else {
                windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    private fun showControls(show: Boolean) {
        val duration = 250L

        binding.run {
            if (controls.isVisible != show) {
                controls.showWithAlpha(show, duration)
            }

            if (viewerViewModel.isMultiMedia.value) {
                if (pageCounter.isVisible != show) {
                    pageCounter.showWithAlpha(show, duration)
                }

                if (listThumbnails.isVisible != show) {
                    listThumbnails.showWithAlpha(show, duration)
                }
            }
        }
    }

    private fun setMediaOrientation(position: Int, isLandscape: Boolean) {
        if (position == RecyclerView.NO_POSITION) return
        mediaLandscapeByPage[position] = isLandscape
        if (position == binding.viewPager.currentItem) {
            updateMediaOrientation()
        }
    }

    private fun setVideoOrientation(position: Int, isLandscape: Boolean) {
        setMediaOrientation(position, isLandscape)
    }

    private fun updateMediaOrientation() {
        val hostActivity = activity ?: return
        val currentPosition = binding.viewPager.currentItem
        val autoRotateEnabled = when (mediaAdapter.getItem(currentPosition)?.type) {
            GalleryMedia.Type.IMAGE -> autoRotateImageEnabled
            GalleryMedia.Type.VIDEO -> autoRotateVideoEnabled
            else -> false
        }
        if (autoRotateEnabled && mediaLandscapeByPage[currentPosition] == true) {
            if (originalRequestedOrientation == null) {
                originalRequestedOrientation = hostActivity.requestedOrientation
            }
            hostActivity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            restoreRequestedOrientation(hostActivity)
        }
    }

    private fun restoreRequestedOrientation(
        hostActivity: android.app.Activity = requireActivity()
    ) {
        originalRequestedOrientation?.let {
            hostActivity.requestedOrientation = it
            originalRequestedOrientation = null
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        originalRequestedOrientation?.let {
            outState.putInt(KEY_ORIGINAL_REQUESTED_ORIENTATION, it)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        val hostActivity = activity
        if (hostActivity != null && !hostActivity.isChangingConfigurations) {
            restoreRequestedOrientation(hostActivity)
        }
        super.onDestroy()
    }

    override fun getTheme(): Int {
        return R.style.ThemeOverlay_App_BottomSheetDialog_MediaViewer
    }

    override fun onDestroyView() {
        super.onDestroyView()
        showSystemBars(true)
        mediaAdapter.clear()
        _binding = null
    }

    companion object {
        const val TAG = "ImageViewerFragment"

        private const val BUNDLE_KEY_IMAGES = "BUNDLE_KEY_IMAGES"
        private const val BUNDLE_KEY_LINK = "BUNDLE_KEY_LINK"
        private const val BUNDLE_KEY_TYPE = "BUNDLE_KEY_TYPE"
        private const val BUNDLE_KEY_PERMALINK = "BUNDLE_KEY_PERMALINK"
        private const val KEY_ORIGINAL_REQUESTED_ORIENTATION =
            "KEY_ORIGINAL_REQUESTED_ORIENTATION"

        fun newInstance(images: List<GalleryMedia>) = MediaViewerFragment().apply {
            arguments = bundleOf(
                BUNDLE_KEY_IMAGES to images
            )
        }

        fun newInstance(link: String, type: MediaType) = newInstance(link, type, null)

        fun newInstance(link: String, type: MediaType, permalink: String?) =
            MediaViewerFragment().apply {
                arguments = bundleOf(
                    BUNDLE_KEY_LINK to link,
                    BUNDLE_KEY_TYPE to type,
                    BUNDLE_KEY_PERMALINK to permalink
                )
            }
    }
}
