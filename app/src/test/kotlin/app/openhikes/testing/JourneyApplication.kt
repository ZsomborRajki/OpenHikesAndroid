package app.openhikes.testing

import dagger.hilt.android.testing.CustomTestApplication

/**
 * Generates `JourneyApplication_Application`, the application every `@HiltAndroidTest` in this
 * module names in `@Config(application = ...)` in place of Hilt's own `HiltTestApplication`, so the
 * application coroutine scope ends with each test. See [ScopeClosingApplication].
 */
@CustomTestApplication(ScopeClosingApplication::class)
interface JourneyApplication
