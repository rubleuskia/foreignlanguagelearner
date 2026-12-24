package com.rubleuskia.foreignlanguagelearner.data.backup

import javax.inject.Qualifier

/**
 * The word explanation cache file (`WordExplanations-v1.json` in the app's cache directory, `WordExplanationCache.defaultFile`
 * on iOS): the `network` module owns the cache, the backup copies its records in and out.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class WordExplanationCacheFile
