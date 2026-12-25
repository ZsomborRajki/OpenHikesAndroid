package app.openhikes.core.common

import javax.inject.Qualifier

/**
 * Qualifier for disk, database, and network I/O coroutine dispatchers.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

/**
 * Qualifier for CPU-bound background computation dispatchers.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DefaultDispatcher

/**
 * Qualifier for main-thread coroutine dispatchers.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MainDispatcher

/**
 * Qualifier for the process-scoped application [kotlinx.coroutines.CoroutineScope].
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

/**
 * Qualifier for the running app's version code, which the watch and the phone tell each other so a
 * walk one version could not take is offered again to another.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppVersionCode
