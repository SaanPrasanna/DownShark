package downshark.engine

enum class Category(val folder: String, private vararg val extensions: String) {
    VIDEO("Video", "mp4", "m4v", "mkv", "webm", "mov", "avi", "flv", "wmv", "mpg", "mpeg", "3gp", "ogv", "ts"),
    MUSIC("Music", "mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav", "wma"),
    IMAGES("Images", "jpg", "jpeg", "png", "gif", "webp", "avif", "bmp", "svg", "heic"),
    DOCUMENTS("Documents", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub", "csv", "rtf", "odt", "srt", "vtt"),
    ARCHIVES("Archives", "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso"),
    APPS("Apps", "apk", "apks", "xapk", "apkm", "exe", "msi", "dmg", "deb"),
    OTHER("Other");

    companion object {
        fun of(fileName: String): Category {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { ext in it.extensions } ?: OTHER
        }
    }
}
