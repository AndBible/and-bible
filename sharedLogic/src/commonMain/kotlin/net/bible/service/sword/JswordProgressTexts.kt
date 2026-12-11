package net.bible.service.sword

import net.bible.sharedcore.platform.CoreStrings
import org.crosswire.common.progress.ProgressTexts

/**
 * Makes JSword name its install/download jobs and sections ("Installing book: X", "Downloading files", "Initializing",
 * "Copying config file", "Done") from the app's translatable [CoreStrings] instead of the untranslatable `JSMsg`
 * bundle. [strings] is resolved on every use, so a language change applies to the next job. Idempotent; called once
 * at app startup (`SharedAppStartup.start`).
 */
fun configureJswordProgressTexts(strings: () -> CoreStrings) {
    ProgressTexts.installingBook = { name -> strings().installingBook(name) }
    ProgressTexts.downloadingFiles = { strings().downloadingFiles }
    ProgressTexts.initializing = { strings().installInitializing }
    ProgressTexts.copyingConfigFile = { strings().installCopyingConfig }
    ProgressTexts.done = { strings().progressDone }
}
