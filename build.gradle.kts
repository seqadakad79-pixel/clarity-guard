import java.io.File

plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
}

// Surface build failures as GitHub Actions annotations (log needs admin).
gradle.buildFinished {
    val failure = this.failure
    if (failure != null) {
        val errFile = File("/tmp/kotlin-errors.txt")
        if (errFile.exists()) {
            errFile.readLines().distinct().take(15).forEach {
                println("::error::KOTLINERR " + it.take(850))
            }
        }
        var cause: Throwable? = failure
        var depth = 0
        while (cause != null && depth < 6) {
            val msg = (cause.message ?: cause.javaClass.name)
                .replace("\n", " | ").take(900)
            println("::error::BUILDFAIL[$depth] $msg")
            cause = cause.cause
            depth++
        }
    }
}
