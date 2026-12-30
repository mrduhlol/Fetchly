package com.fetchly.app

import androidx.lifecycle.ViewModel
import com.fetchly.app.domain.session.IncomingLinks
import com.fetchly.app.domain.session.ResolveSession

/**
 * Activity-scoped resolve and incoming-link state.
 *
 * Retained across configuration changes for a single [MainActivity] instance,
 * while isolating concurrent multi-task or multi-window launches from
 * overwriting each other's resolved media, batch handoff, or VIEW intents.
 */
class ActivitySessionViewModel : ViewModel() {
    val session = ResolveSession()
    val incoming = IncomingLinks()

    /**
     * Returns true when a saved pending link should be re-delivered after
     * process death (fresh ViewModel with empty [incoming]), and false across
     * ordinary configuration changes where [incoming] already retains it.
     */
    internal fun shouldRestorePendingLink(savedLink: String?): Boolean =
        !savedLink.isNullOrBlank() && incoming.text.value == null
}
