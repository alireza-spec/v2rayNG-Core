import org.gradle.api.artifacts.transform.InputArtifact
import org.gradle.api.artifacts.transform.TransformAction
import org.gradle.api.artifacts.transform.TransformOutputs
import org.gradle.api.artifacts.transform.TransformParameters
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * libv2ray.aar (gomobile, in libs/) and ca.psiphon:psiphontunnel (also
 * gomobile-based) both bundle the gomobile runtime classes under go.*,
 * which fails checkDuplicateClasses. Strip go classes from the Psiphon AAR
 * only; the copy from libv2ray.aar stays and serves both (go.Seq is the
 * stable gomobile JNI bridge, looked up by name from native code).
 * Removal condition: Psiphon ships an AAR without go.* classes, or
 * libv2ray stops bundling them.
 */
abstract class StripGoClassesTransform : TransformAction<TransformParameters.None> {
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    @get:InputArtifact
    abstract val inputArtifact: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        val input = inputArtifact.get().asFile
        val output = outputs.file(input.name)
        ZipInputStream(input.inputStream().buffered()).use { zipIn ->
            ZipOutputStream(output.outputStream().buffered()).use { zipOut ->
                var entry = zipIn.nextEntry
                while (entry != null) {
                    val bytes = zipIn.readBytes()
                    val isJar = entry.name == "classes.jar" ||
                        (entry.name.startsWith("libs/") && entry.name.endsWith(".jar"))
                    zipOut.putNextEntry(ZipEntry(entry.name))
                    zipOut.write(if (isJar) stripGoEntries(bytes) else bytes)
                    zipOut.closeEntry()
                    entry = zipIn.nextEntry
                }
            }
        }
    }

    private fun stripGoEntries(jarBytes: ByteArray): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipInputStream(ByteArrayInputStream(jarBytes)).use { jarIn ->
            ZipOutputStream(buffer).use { jarOut ->
                var entry = jarIn.nextEntry
                while (entry != null) {
                    val bytes = jarIn.readBytes()
                    if (!entry.name.startsWith("go/")) {
                        jarOut.putNextEntry(ZipEntry(entry.name))
                        jarOut.write(bytes)
                        jarOut.closeEntry()
                    }
                    entry = jarIn.nextEntry
                }
            }
        }
        return buffer.toByteArray()
    }
}

