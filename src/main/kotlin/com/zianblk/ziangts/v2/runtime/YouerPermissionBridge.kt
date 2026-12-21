package com.zianblk.ziangts.v2.runtime

import com.zianblk.ziangts.ZianGts

/**
 * Youer/Paper wraps Brigadier commands with Bukkit's VanillaCommandWrapper.
 * That wrapper assigns the root command the permission `minecraft.command.ziangts`,
 * which is OP-only by default when the permission is not registered.
 *
 * On a hybrid Bukkit server we register only that root permission with default TRUE
 * so ordinary players can execute /ZianGTS and /ZianGTS open. Administrative children
 * remain protected by their Brigadier permission-level checks.
 *
 * Everything is reflective so pure NeoForge installations do not gain a hard Bukkit
 * dependency and simply skip this bridge.
 */
object YouerPermissionBridge {
    private const val ROOT_PERMISSION = "minecraft.command.ziangts"

    fun registerPlayerAccess(){register("minecraft.command.ziangts");register("minecraft.command.gts");register("minecraft.command.zianstorage",description="Allows dispatch to /zianstorage; each mod branch checks its own permission")}
    internal const val ADMIN_STORAGE = "ziangts.admin.storage"
    private fun register(rootPermission:String,default:String="TRUE",description:String="Allows players to open the Zian GTS market") {
        try {
            val bukkitClass = Class.forName("org.bukkit.Bukkit")
            val pluginManager = bukkitClass.getMethod("getPluginManager").invoke(null) ?: return
            val pluginManagerClass = Class.forName("org.bukkit.plugin.PluginManager")
            val existing = pluginManagerClass.getMethod("getPermission", String::class.java)
                .invoke(pluginManager, rootPermission)

            if (existing != null) {
                ZianGts.LOGGER.info("Youer/Bukkit permission {} already exists; leaving its configured default unchanged", rootPermission)
                return
            }

            val permissionClass = Class.forName("org.bukkit.permissions.Permission")
            val permissionDefaultClass = Class.forName("org.bukkit.permissions.PermissionDefault")
            val defaultTrue = permissionDefaultClass.getField(default).get(null)
            val permission = permissionClass
                .getConstructor(String::class.java, String::class.java, permissionDefaultClass)
                .newInstance(
                    rootPermission,
                    description,
                    defaultTrue
                )

            pluginManagerClass.getMethod("addPermission", permissionClass).invoke(pluginManager, permission)
            ZianGts.LOGGER.info("Registered Youer/Bukkit permission {} with default {}", rootPermission, default)
        } catch (_: ClassNotFoundException) {
            // Pure NeoForge: Bukkit is not present, so no bridge is necessary.
        } catch (error: Throwable) {
            ZianGts.LOGGER.warn("Could not register Youer/Bukkit permission bridge for {}", rootPermission, error)
        }
    }
}
