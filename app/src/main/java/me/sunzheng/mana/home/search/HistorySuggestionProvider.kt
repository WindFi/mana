package me.sunzheng.mana.home.search

import android.content.SearchRecentSuggestionsProvider

/**
 * Created by Sun on 2017/9/11.
 */
class HistorySuggestionProvider : SearchRecentSuggestionsProvider() {

    override fun onCreate(): Boolean {
        setupSuggestions(authorityOf(context?.packageName), MODE)
        return super.onCreate()
    }

    companion object {
        const val AUTHORITY_SUFFIX = "historysugestionprovider"
        const val AUTHORITY = "me.sunzheng.mana.$AUTHORITY_SUFFIX"
        const val MODE = DATABASE_MODE_QUERIES

        /**
         * Derives runtime ContentProvider authority matching `${applicationId}.historysugestionprovider`.
         */
        @JvmStatic
        fun authorityOf(packageName: String?): String {
            val normalized = packageName?.trim().orEmpty()
            return if (normalized.isEmpty()) {
                AUTHORITY
            } else {
                "$normalized.$AUTHORITY_SUFFIX"
            }
        }
    }
}
