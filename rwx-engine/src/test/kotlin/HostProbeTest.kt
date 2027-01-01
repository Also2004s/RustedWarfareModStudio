import io.github.rwx.host.RwxEngineHost
import java.io.File
import kotlin.test.Test

class HostProbeTest {
    private fun probe(label: String, mod: File) {
        val assets = File("../.workbuddy/tmp/engine-ref/RWX/assets").absoluteFile
        RwxEngineHost.bootstrap(mod.absoluteFile.parentFile, assets, null)
        val abs = mod.absoluteFile.absolutePath
        val lsAbs = com.corrodinggames.rts.gameFramework.file.FileHelper.listFiles(abs)
        println("PROBE[$label] abs=$abs listAbs=${lsAbs?.size} lastErr=${com.corrodinggames.rts.gameFramework.file.FileHelper.getLastError()} first=${lsAbs?.take(5)}")
        val lsRel = com.corrodinggames.rts.gameFramework.file.FileHelper.listFiles(mod.name)
        println("PROBE[$label] listRel=${lsRel?.size} lastErr=${com.corrodinggames.rts.gameFramework.file.FileHelper.getLastError()} first=${lsRel?.take(5)}")
        val r = RwxEngineHost.loadSingleMod(mod.absoluteFile)
        println("PROBE[$label] all=${r.allConfigs.size} active=${r.activeConfigs.size} errors=${r.errors.size} warnings=${r.warnings.size} last=${r.lastErrorMessage}")
        println("PROBE[$label] firstErrors=" + r.errors.take(3))
    }

    @Test
    fun probeMods() {
        probe("renji", File("../.workbuddy/tmp/engine-v4/phone-mod-latest/mod"))
        probe("quanzhifashi", File("../.workbuddy/tmp/engine-v5/mod"))
    }
}