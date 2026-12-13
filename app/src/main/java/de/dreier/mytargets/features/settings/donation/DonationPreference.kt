/*
 * Copyright (C) 2026 MyTargets contributors
 *
 * This file is part of MyTargets.
 *
 * MyTargets is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 2
 * as published by the Free Software Foundation.
 *
 * MyTargets is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 */

package de.dreier.mytargets.features.settings.donation

import android.widget.ProgressBar
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import de.dreier.mytargets.BuildConfig
import de.dreier.mytargets.R
import kotlinx.coroutines.launch

/**
 * The settings entry "Daten spenden": confirm, send, thank or offer to try
 * again. Hidden when the build carries no drop link (data donation design).
 */
object DonationPreference {

    const val KEY = "donation"

    fun attach(fragment: PreferenceFragmentCompat) {
        val preference: Preference = fragment.findPreference(KEY) ?: return
        preference.isVisible = BuildConfig.DONATION_URL.isNotEmpty()
        preference.setOnPreferenceClickListener {
            confirm(fragment)
            true
        }
    }

    private fun confirm(fragment: PreferenceFragmentCompat) {
        AlertDialog.Builder(fragment.requireContext())
            .setTitle(R.string.donation_title)
            .setMessage(R.string.donation_confirm)
            .setPositiveButton(R.string.donation_send) { _, _ -> send(fragment) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun send(fragment: PreferenceFragmentCompat) {
        if (!fragment.isAdded) return
        val context = fragment.requireContext()
        val progress = AlertDialog.Builder(context)
            .setTitle(R.string.donation_progress)
            .setView(ProgressBar(context).apply { isIndeterminate = true; setPadding(0, 48, 0, 48) })
            .setCancelable(false)
            .show()
        fragment.lifecycleScope.launch {
            val result = try {
                DonationUpload.donate(context.applicationContext)
            } finally {
                // The activity may be gone (theme or language change while sending).
                if (progress.isShowing) runCatching { progress.dismiss() }
            }
            if (!fragment.isAdded) return@launch
            val builder = AlertDialog.Builder(fragment.requireContext()).setTitle(R.string.donation_title)
            when (result) {
                DonationUpload.Result.Done -> builder.setMessage(R.string.donation_done)
                    .setPositiveButton(android.R.string.ok, null)
                is DonationUpload.Result.Failed -> if (result.linkClosed) {
                    builder.setMessage(R.string.donation_link_closed).setPositiveButton(android.R.string.ok, null)
                } else {
                    builder.setMessage(R.string.donation_failed)
                        .setPositiveButton(R.string.donation_retry) { _, _ -> send(fragment) }
                        .setNegativeButton(android.R.string.cancel, null)
                }
            }
            builder.show()
        }
    }
}
