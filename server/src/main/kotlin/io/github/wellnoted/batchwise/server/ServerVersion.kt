package io.github.wellnoted.batchwise.server

/** The running build, for `/health`. The jar manifest carries it; `BATCHWISE_VERSION` overrides it (e.g. an image tag). */
object ServerVersion {
    val current: String by lazy {
        System.getenv("BATCHWISE_VERSION")?.takeIf { it.isNotBlank() }
            ?: ServerVersion::class.java.`package`?.implementationVersion
            ?: "dev"
    }
}
