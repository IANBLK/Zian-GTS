package com.zianblk.ziangts.v2.runtime

import com.mojang.brigadier.CommandDispatcher
import net.minecraft.commands.CommandSourceStack
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class V2CommandsTest {
    @Test fun onlyZianGtsRootIsRegisteredWithExistingSubcommands() {
        val dispatcher = CommandDispatcher<CommandSourceStack>()
        V2Commands.register(dispatcher)
        val root = dispatcher.root.getChild("ZianGTS")
        assertNotNull(root)
        assertNull(dispatcher.root.getChild("gtsv2"))
        assertNotNull(root.command)
        for (name in listOf("open", "status", "recovery")) assertNotNull(root.getChild(name))
        assertNotNull(root.getChild("recovery").getChild("resolve").getChild("operation").getChild("confirm"))
    }

    @Test fun everyNodeUnderThePublicRootHasAnExplicitRequires() {
        val dispatcher = CommandDispatcher<CommandSourceStack>()
        V2Commands.register(dispatcher)
        val unset = net.minecraft.commands.Commands.literal("x").build().requirement
        fun walk(node: com.mojang.brigadier.tree.CommandNode<CommandSourceStack>, path: String) {
            assertNotSame(unset, node.requirement, "missing .requires on $path")
            node.children.forEach { walk(it, path + " " + it.name) }
        }
        walk(dispatcher.root.getChild("ZianGTS"), "ZianGTS")
        walk(dispatcher.root.getChild("gts"), "gts")
    }
}
