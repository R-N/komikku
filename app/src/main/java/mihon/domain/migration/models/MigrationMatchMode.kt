package mihon.domain.migration.models

/**
 * How the migration target is picked among the matches found in the migration sources.
 */
enum class MigrationMatchMode {
    /** First match following the migration sources order. */
    SOURCE_PRIORITY,

    /** Match with the most chapters. */
    MOST_CHAPTERS,

    /** Match with the highest latest chapter number. */
    HIGHEST_CHAPTER,

    /** Match with the most recently uploaded chapter. */
    LATEST_UPLOAD,
}

/** Which matches are hidden by comparing their latest chapter with the entry being migrated. */
enum class MigrationLatestChapterFilter {
    /** Show every match. */
    SHOW_ALL,

    /** Hide matches behind the current entry; same latest chapter is kept (dead or blocked source). */
    HIDE_OLDER,

    /** Hide matches without a newer latest chapter than the current entry. */
    HIDE_NOT_NEWER,
}
