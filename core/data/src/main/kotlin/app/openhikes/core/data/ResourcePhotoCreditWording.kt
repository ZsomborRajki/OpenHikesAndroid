package app.openhikes.core.data

import android.content.Context
import app.openhikes.core.common.photos.PhotoCreditWording
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * A shared photo's credit in the app's language: the same words the viewers draw over a Commons
 * photo, read when the share is prepared so a language changed since is followed.
 */
internal class ResourcePhotoCreditWording @Inject constructor(
    @ApplicationContext private val context: Context
) : PhotoCreditWording {
    override fun byAuthorUnderLicense(author: String, license: String): String =
        context.getString(R.string.photo_share_credit_by_license, author, license)

    override fun byAuthor(author: String): String = context.getString(R.string.photo_share_credit_by, author)

    override fun underLicense(license: String): String =
        context.getString(R.string.photo_share_credit_license_only, license)
}
