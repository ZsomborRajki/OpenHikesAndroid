package app.openhikes.core.data

import java.io.IOException

/** The saved hike could not be read in full, before opening any output file. */
class HikeExportReadException(cause: Throwable? = null) : IOException(cause)
