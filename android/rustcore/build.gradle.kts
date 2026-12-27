import javax.inject.Inject
import org.gradle.process.ExecOperations

// Builds the shared Rust core (../../core) and its Kotlin bindings.
// Needs rustup with the aarch64-linux-android target, and cargo-ndk.

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.example.ecolink.rustcore"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    ndkVersion = "29.0.14206865"

    defaultConfig {
        minSdk = 35
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(variantOf(libs.jna) { artifactType("aar") })
}

abstract class CargoTask @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val workspace: DirectoryProperty

    protected fun cargo(environment: Map<String, String>, vararg arguments: String) {
        // Android Studio does not always inherit the PATH set by rustup.
        val home = File(System.getProperty("user.home"), ".cargo/bin")
        val cargo = listOf("cargo.exe", "cargo").map(home::resolve).firstOrNull(File::exists)
        exec.exec {
            workingDir(workspace)
            environment(environment)
            commandLine(listOf(cargo?.path ?: "cargo") + arguments)
        }
    }
}

abstract class BuildRustLibrary @Inject constructor(exec: ExecOperations) : CargoTask(exec) {
    @get:Input
    abstract val minSdk: Property<Int>

    @get:Internal
    abstract val ndk: DirectoryProperty

    @get:OutputDirectory
    abstract val libraries: DirectoryProperty

    @TaskAction
    fun build() {
        // Every Android 15+ phone and tablet is 64-bit ARM.
        cargo(
            mapOf(
                "ANDROID_NDK_HOME" to ndk.get().asFile.path,
                // Error messages contain source paths. They must not show who built the app.
                "CARGO_ENCODED_RUSTFLAGS" to "--remap-path-prefix=${System.getProperty("user.home")}=~",
            ),
            "ndk", "-t", "arm64-v8a", "-P", minSdk.get().toString(),
            "-o", libraries.get().asFile.path,
            "build", "--package", "ecolink-core", "--lib", "--release", "--locked",
        )
    }
}

abstract class GenerateRustBindings @Inject constructor(exec: ExecOperations) : CargoTask(exec) {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val libraries: DirectoryProperty

    @get:OutputDirectory
    abstract val bindings: DirectoryProperty

    @TaskAction
    fun generate() {
        val library = libraries.get().file("arm64-v8a/libecolink_core.so").asFile
        cargo(
            emptyMap(),
            "run", "--quiet", "--locked", "--package", "uniffi-bindgen", "--",
            "generate", library.path, "--language", "kotlin", "--no-format",
            "--out-dir", bindings.get().asFile.path,
        )
    }
}

val coreDirectory = rootProject.layout.projectDirectory.dir("../core")
val coreSources = fileTree(coreDirectory) {
    include("**/*.rs", "**/*.toml", "Cargo.lock", "proto/*.proto")
    exclude("target", "peer", "*/tests")
}

val buildRustLibrary = tasks.register<BuildRustLibrary>("buildRustLibrary") {
    sources.from(coreSources)
    workspace = coreDirectory
    minSdk = 35
    ndk = androidComponents.sdkComponents.ndkDirectory
}

val generateRustBindings = tasks.register<GenerateRustBindings>("generateRustBindings") {
    sources.from(coreSources)
    workspace = coreDirectory
    libraries = buildRustLibrary.flatMap { it.libraries }
}

androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildRustLibrary, BuildRustLibrary::libraries)
    variant.sources.kotlin?.addGeneratedSourceDirectory(generateRustBindings, GenerateRustBindings::bindings)
}
