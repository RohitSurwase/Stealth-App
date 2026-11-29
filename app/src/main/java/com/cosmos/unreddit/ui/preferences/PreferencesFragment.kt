package com.cosmos.unreddit.ui.preferences

import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.annotation.StringRes
import androidx.core.view.children
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import androidx.recyclerview.widget.RecyclerView
import com.cosmos.unreddit.R
import com.cosmos.unreddit.data.model.preferences.ContentPreferences.PreferencesKeys
import com.cosmos.unreddit.data.model.preferences.DataPreferences
import com.cosmos.unreddit.data.model.preferences.DataPreferences.RedditSource.REDDIT
import com.cosmos.unreddit.data.model.preferences.DataPreferences.RedditSource.REDDIT_SCRAP
import com.cosmos.unreddit.data.model.preferences.DataPreferences.RedditSource.TEDDIT
import com.cosmos.unreddit.data.model.preferences.MediaPreferences
import com.cosmos.unreddit.data.model.preferences.UiPreferences
import com.cosmos.unreddit.databinding.LayoutPreferenceListBinding
import com.cosmos.unreddit.ui.policydisclaimer.PolicyDisclaimerDialogFragment
import com.cosmos.unreddit.ui.redditsource.RedditSourceDialogFragment
import com.cosmos.unreddit.util.extension.applyWindowInsets
import com.cosmos.unreddit.util.extension.getNavOptions
import com.cosmos.unreddit.util.extension.latest
import com.cosmos.unreddit.util.extension.launchRepeat
import com.cosmos.unreddit.util.extension.restart
import com.cosmos.unreddit.util.extension.serializable
import com.cosmos.unreddit.util.extension.unredditApplication
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class PreferencesFragment : PreferenceFragmentCompat() {

    private var _binding: LayoutPreferenceListBinding? = null
    private val binding get() = _binding!!

    private val viewModel: PreferencesViewModel by activityViewModels()

    private var nightModePreference: Preference? = null
    private var leftHandedModePreference: SwitchPreferenceCompat? = null
    private var showNsfwPreference: SwitchPreferenceCompat? = null
    private var showNsfwPreviewPreference: SwitchPreferenceCompat? = null
    private var showSpoilerPreviewPreference: SwitchPreferenceCompat? = null
    private var autoRotateImagePreference: SwitchPreferenceCompat? = null
    private var autoRotateVideoPreference: SwitchPreferenceCompat? = null
    private var backupPreference: Preference? = null
    private var sourcePreference: Preference? = null
    private var redditSourceValue: Int = REDDIT.value
    private var customUserAgentPreference: EditTextPreference? = null
    private var privacyEnhancerPreference: Preference? = null
    private var aboutPreference: Preference? = null
    private var policyDisclaimerPreference: Preference? = null

    private val navOptions: NavOptions by lazy { getNavOptions() }

    private lateinit var onBackPressedCallback: OnBackPressedCallback

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedCallback = requireActivity().onBackPressedDispatcher.addCallback(this) {
            findNavController().navigateUp()
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)
        initPreferences()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.applyWindowInsets(bottom = false)

        _binding = LayoutPreferenceListBinding.bind(view)

        // Retrieve the preference list to configure the RecyclerView
        val list = binding.listContainer.children.find { it is RecyclerView } as RecyclerView?
        list?.apply {
            applyWindowInsets(left = false, top = false, right = false)
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }

        initResultListener()
        bindViewModel()
    }

    private fun initPreferences() {
        nightModePreference = findPreference<Preference>(
            UiPreferences.PreferencesKeys.NIGHT_MODE.name
        )?.apply {
            setOnPreferenceClickListener {
                viewModel.nightMode.latest?.let { mode ->
                    UiPreferences.NightMode.asIndex(mode)?.let { index ->
                        showNightModeDialog(index)
                    }
                }
                true
            }
        }

        leftHandedModePreference = findPreference<SwitchPreferenceCompat>(
            UiPreferences.PreferencesKeys.LEFT_HANDED_MODE.name
        )?.apply {
            setOnPreferenceChangeListener { _, newValue ->
                viewModel.setLeftHandedMode(newValue as Boolean)
                true
            }
        }

        showNsfwPreference = findPreference<SwitchPreferenceCompat>(
            PreferencesKeys.SHOW_NSFW.name
        )?.apply {
            setOnPreferenceChangeListener { _, newValue ->
                val willBeOn = newValue as Boolean
                // Turning NSFW off always works (app-side filter). Turning it
                // on while Redlib is active may not, because Redlib decides from
                // its own settings and only honours the cookie we send — gate it
                // behind the caveat dialog and apply once acknowledged.
                if (willBeOn && redditSourceValue == TEDDIT.value) {
                    showRedlibNsfwCaveat { viewModel.setShowNsfw(true) }
                    false
                } else {
                    viewModel.setShowNsfw(willBeOn)
                    true
                }
            }
        }

        showNsfwPreviewPreference = findPreference<SwitchPreferenceCompat>(
            PreferencesKeys.SHOW_NSFW_PREVIEW.name
        )?.apply {
            setOnPreferenceChangeListener { _, newValue ->
                viewModel.setShowNsfwPreview(newValue as Boolean)
                true
            }
        }

        showSpoilerPreviewPreference = findPreference<SwitchPreferenceCompat>(
            PreferencesKeys.SHOW_SPOILER_PREVIEW.name
        )?.apply {
            setOnPreferenceChangeListener { _, newValue ->
                viewModel.setShowSpoilerPreview(newValue as Boolean)
                true
            }
        }

        autoRotateImagePreference = findPreference<SwitchPreferenceCompat>(
            MediaPreferences.PreferencesKeys.AUTO_ROTATE_IMAGE.name
        )?.apply {
            setOnPreferenceChangeListener { _, newValue ->
                viewModel.setAutoRotateImage(newValue as Boolean)
                true
            }
        }

        autoRotateVideoPreference = findPreference<SwitchPreferenceCompat>(
            MediaPreferences.PreferencesKeys.AUTO_ROTATE_VIDEO.name
        )?.apply {
            setOnPreferenceChangeListener { _, newValue ->
                viewModel.setAutoRotateVideo(newValue as Boolean)
                true
            }
        }

        backupPreference = findPreference<Preference>("backup")?.apply {
            setOnPreferenceClickListener {
                openBackup()
                true
            }
        }

        sourcePreference = findPreference<Preference?>(
            DataPreferences.PreferencesKeys.REDDIT_SOURCE.name
        )?.apply {
            setOnPreferenceClickListener {
                viewModel.redditSource.latest?.let { source ->
                    showRedditSourceDialog(source.first, source.second)
                }
                true
            }
        }

        customUserAgentPreference = findPreference<EditTextPreference>(
            DataPreferences.PreferencesKeys.CUSTOM_USER_AGENT.name
        )?.apply {
            setOnPreferenceChangeListener { _, newValue ->
                viewModel.setCustomUserAgent(newValue?.toString().orEmpty().trim())
                true
            }
        }

        privacyEnhancerPreference = findPreference<Preference?>(
            DataPreferences.PreferencesKeys.PRIVACY_ENHANCER.name
        )?.apply {
            setOnPreferenceClickListener {
                openPrivacyEnhancer()
                true
            }
        }

        aboutPreference = findPreference<Preference>("about")?.apply {
            setOnPreferenceClickListener {
                openAbout()
                true
            }
        }

        policyDisclaimerPreference = findPreference<Preference>("policy_disclaimer")?.apply {
            setOnPreferenceClickListener {
                showPolicyDisclaimer()
                true
            }
        }
    }

    private fun initResultListener() {
        childFragmentManager.setFragmentResultListener(
            RedditSourceDialogFragment.REQUEST_KEY_SOURCE,
            viewLifecycleOwner
        ) { _, bundle ->
            if (bundle.getBoolean(RedditSourceDialogFragment.KEY_REFRESH, false)) {
                val source = bundle.serializable<DataPreferences.RedditSource>(
                    RedditSourceDialogFragment.KEY_SOURCE
                ) ?: REDDIT
                val instance = bundle.serializable<String>(
                    RedditSourceDialogFragment.KEY_INSTANCE
                ).orEmpty()
                viewLifecycleOwner.lifecycleScope.launch {
                    val refreshed = viewModel.refreshRedlibInstances()
                    if (!refreshed) {
                        Toast.makeText(
                            requireContext(),
                            R.string.redlib_refresh_instances_failed,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    showRedditSourceDialog(source.value, instance)
                }
                return@setFragmentResultListener
            }

            val source = bundle.serializable(RedditSourceDialogFragment.KEY_SOURCE)
                ?: REDDIT
            val instance = bundle.serializable<String>(RedditSourceDialogFragment.KEY_INSTANCE)

            when (source) {
                REDDIT -> {
                    // Update value without asking for confirmation
                    updateRedditSource(source.value)
                }

                TEDDIT -> {
                    // Show disclaimer to user
                    showRedditSourceDisclaimer(
                        R.string.dialog_reddit_source_disclaimer_body,
                        source,
                        instance,
                        true
                    )
                }

                REDDIT_SCRAP -> {
                    showRedditSourceDisclaimer(
                        R.string.dialog_reddit_source_scrap_disclaimer_body,
                        source,
                        null
                    )
                }
            }
        }
    }

    private fun bindViewModel() {
        launchRepeat(Lifecycle.State.STARTED) {
            launch {
                viewModel.nightMode.collect {
                    UiPreferences.NightMode.asIndex(it)?.let { index ->
                        val nightModeArray =
                            resources.getStringArray(R.array.pref_night_mode_labels)
                        nightModePreference?.summary = nightModeArray.getOrNull(index)
                    }
                }
            }

            launch {
                viewModel.customUserAgent.collect { userAgent ->
                    customUserAgentPreference?.apply {
                        text = userAgent
                        summary = userAgent.ifBlank {
                            getString(R.string.preference_custom_user_agent_default)
                        }
                    }
                }
            }

            launch {
                viewModel.leftHandedMode.collect { leftHandedMode ->
                    leftHandedModePreference?.isChecked = leftHandedMode
                }
            }

            launch {
                viewModel.showNsfw.collect { showNsfw ->
                    showNsfwPreference?.isChecked = showNsfw
                    showNsfwPreviewPreference?.isEnabled = showNsfw
                }
            }

            launch {
                viewModel.showNsfwPreview.collect { showNsfwPreview ->
                    showNsfwPreviewPreference?.isChecked = showNsfwPreview
                }
            }

            launch {
                viewModel.showSpoilerPreview.collect { showSpoilerPreview ->
                    showSpoilerPreviewPreference?.isChecked = showSpoilerPreview
                }
            }

            launch {
                viewModel.autoRotateImage.collect { autoRotateImage ->
                    autoRotateImagePreference?.isChecked = autoRotateImage
                }
            }

            launch {
                viewModel.autoRotateVideo.collect { autoRotateVideo ->
                    autoRotateVideoPreference?.isChecked = autoRotateVideo
                }
            }

            launch {
                viewModel.redditSource.collect { value ->
                    redditSourceValue = value.first
                    DataPreferences.RedditSource.fromValue(value.first).let {
                        val summary = when (it) {
                            REDDIT -> getString(R.string.preference_reddit_source_reddit)

                            REDDIT_SCRAP -> {
                                getString(R.string.preference_reddit_source_reddit_scrap)
                            }

                            TEDDIT -> {
                                String.format(
                                    "%s - %s",
                                    getString(R.string.preference_reddit_source_teddit),
                                    value.second
                                )
                            }
                        }
                        sourcePreference?.summary = summary
                        // The NSFW toggle's cookie only matters for Redlib, so
                        // surface the caveat there and keep the plain wording for
                        // the other sources.
                        showNsfwPreference?.summary = if (it == TEDDIT) {
                            getString(R.string.preference_show_nsfw_summary_redlib)
                        } else {
                            getString(R.string.preference_show_nsfw_summary)
                        }
                    }
                }
            }

            launch {
                viewModel.privacyEnhancerEnabled.collect { enabled ->
                    privacyEnhancerPreference?.summary = if (enabled) {
                        getString(R.string.preference_privacy_enhancer_enabled)
                    } else {
                        getString(R.string.preference_privacy_enhancer_disabled)
                    }
                }
            }
        }
    }

    private fun showNightModeDialog(checkedItem: Int) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.dialog_night_mode_title)
            .setSingleChoiceItems(R.array.pref_night_mode_labels, checkedItem) { dialog, which ->
                UiPreferences.NightMode.asMode(which)?.let { mode ->
                    updateNightMode(mode)
                    dialog.dismiss()
                }
            }
            .show()
    }

    private fun updateNightMode(mode: Int) {
        unredditApplication?.appTheme = mode
        activity?.recreate() // Recreate activity to force the change between dark and amoled
        viewModel.setNightMode(mode)
    }

    private fun showRedditSourceDialog(source: Int, instance: String) {
        RedditSourceDialogFragment.show(
            childFragmentManager,
            DataPreferences.RedditSource.fromValue(source),
            instance,
            viewModel.redlibInstances
        )
    }

    private fun showRedditSourceDisclaimer(
        @StringRes message: Int,
        source: DataPreferences.RedditSource,
        instance: String?,
        restartRequired: Boolean = false
    ) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.dialog_reddit_source_disclaimer_title)
            .setMessage(message)
            .setPositiveButton(R.string.ok) { _, _ ->
                // Ignore
            }
            .setNeutralButton(R.string.dialog_cancel) { dialog, _ ->
                dialog.dismiss()
            }
            .setCancelable(false)
            .show()
            .apply {
                getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                    updateRedditSource(source.value, instance)
                    if (restartRequired) {
                        showRestartRequiredDialog()
                    }
                    dismiss()
                }
            }
    }

    private fun showRestartRequiredDialog() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.dialog_restart_required_title)
            .setMessage(R.string.dialog_restart_required_message)
            .setPositiveButton(R.string.ok) { _, _ ->
                // Ignore
            }
            .setNeutralButton(R.string.dialog_restart_required_later) { dialog, _ ->
                dialog.dismiss()
            }
            .setCancelable(false)
            .show()
            .apply {
                getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                    requireContext().restart()
                    dismiss()
                }
            }
    }

    private fun showRedlibNsfwCaveat(onConfirm: () -> Unit) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.dialog_redlib_nsfw_caveat_title)
            .setMessage(R.string.dialog_redlib_nsfw_caveat_body)
            .setPositiveButton(R.string.ok) { _, _ -> onConfirm() }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun updateRedditSource(source: Int, instance: String? = null) {
        viewModel.setRedditSource(source, instance)
    }

    private fun openBackup() {
        findNavController().navigate(PreferencesFragmentDirections.openBackup(), navOptions)
    }

    private fun openAbout() {
        findNavController().navigate(PreferencesFragmentDirections.openAbout(), navOptions)
    }

    private fun showPolicyDisclaimer() {
        PolicyDisclaimerDialogFragment.show(parentFragmentManager)
    }

    private fun openPrivacyEnhancer() {
        findNavController().navigate(
            PreferencesFragmentDirections.openPrivacyEnhancer(),
            navOptions
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "PreferencesFragment"
    }
}
