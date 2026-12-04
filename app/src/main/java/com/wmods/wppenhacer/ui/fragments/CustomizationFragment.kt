package com.wmods.wppenhacer.ui.fragments

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.ui.TelegramPreset
import com.wmods.wppenhacer.ui.fragments.base.BasePreferenceFragment

class CustomizationFragment : BasePreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        super.onCreatePreferences(savedInstanceState, rootKey)
        setPreferencesFromResource(R.xml.fragment_customization, rootKey)
        setupTelegramMode()
    }

    private fun setupTelegramMode() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())

        findPreference<Preference>("tg_mode_apply")?.setOnPreferenceClickListener {
            val themes = TelegramPreset.Theme.entries.toTypedArray()
            val names = arrayOf(
                getString(R.string.tg_mode_theme_dark),
                getString(R.string.tg_mode_theme_light),
                getString(R.string.tg_mode_theme_black),
                getString(R.string.tg_mode_theme_amoled_style),
            )
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.tg_mode_choose_theme)
                .setItems(names) { _, which ->
                    TelegramPreset.apply(prefs, themes[which])
                    Toast.makeText(requireContext(), R.string.tg_mode_done, Toast.LENGTH_LONG).show()
                    requireActivity().recreate()
                }
                .show()
            true
        }

        findPreference<Preference>("tg_mode_reset")?.setOnPreferenceClickListener {
            TelegramPreset.reset(prefs)
            Toast.makeText(requireContext(), R.string.tg_mode_reset_done, Toast.LENGTH_LONG).show()
            requireActivity().recreate()
            true
        }
    }

    override fun onResume() {
        super.onResume()
        setDisplayHomeAsUpEnabled(false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val activityIntent = activity?.intent
        val scrollToKey = activityIntent?.getStringExtra("scroll_to_preference")
        if (scrollToKey != null) {
            scrollToPreference(scrollToKey)
            activityIntent.removeExtra("scroll_to_preference")
        }
    }
}
