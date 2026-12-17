package app.openhikes.core.testing

import app.openhikes.core.common.photos.PhotoCreditWording

/** The English credit wording the app's `values/strings.xml` gives, for tests off Android. */
object TestPhotoCreditWording : PhotoCreditWording {
    override fun byAuthorUnderLicense(author: String, license: String): String = "Photo by $author · $license"

    override fun byAuthor(author: String): String = "Photo by $author"

    override fun underLicense(license: String): String = "Photo · $license"
}
