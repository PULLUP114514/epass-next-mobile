package cc.iccmc.epassnext.manager.material

import cc.iccmc.epassnext.manager.model.MaterialStorage
import cc.iccmc.epassnext.manager.model.RemoteMaterialInfo
import cc.iccmc.epassnext.manager.repository.LibraryDevice
import java.io.File

class RemoteMaterialStore(
    private val repo: LibraryDevice,
    cacheDir: File
) {
    private val operators = OperatorLibrary(repo, cacheDir)
    suspend fun catalog(storage: MaterialStorage? = null): List<RemoteMaterialInfo> =
        operators.catalog().filter { storage == null || it.storage == storage }

    suspend fun fetchIcon(item: RemoteMaterialInfo): File? = operators.thumbnail(item)

    internal val packages = OperatorPackages(repo)

    suspend fun download(material: RemoteMaterialInfo, localStore: LocalMaterialStore, onPath: (String) -> Unit = {},
                         onProgress: (String, Long, Long, Boolean) -> Unit) {
        localStore.receive(material.uuid) { directory -> packages.download(material, directory, onPath, onProgress) }
    }

    suspend fun delete(material: RemoteMaterialInfo) = packages.delete(material)
}
