plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
}

// Surface build failures as GitHub Actions annotations (log needs admin).
gradle.buildFinished {
    val failure = this.failure
    if (failure != null) {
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
