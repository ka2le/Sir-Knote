package dev.kalle.aichat

internal const val DEFAULT_MTP_DRAFT_TOKENS = 3
internal const val MIN_MTP_DRAFT_TOKENS = 1
internal const val MAX_MTP_DRAFT_TOKENS = 16
internal fun savedMtpDraftTokens(value: Int) = value.takeIf { it in MIN_MTP_DRAFT_TOKENS..MAX_MTP_DRAFT_TOKENS }
    ?: DEFAULT_MTP_DRAFT_TOKENS
