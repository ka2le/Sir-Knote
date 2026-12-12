package dev.kalle.aichat

// Paused until phone models handle these interactions reliably. Keep saved prompts
// and action code so they can return without losing the user's configuration.
internal object ModelFeatures {
    const val AUTOCOMPLETE = false
    const val FOLLOW_UP = false
    const val PAGE_ACTIONS = false
}
