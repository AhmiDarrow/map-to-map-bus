package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** Each Lua file the game runs by name: lets {@link Relocate} tell whose world map labels are being added. */
@Patch(className = "zombie.Lua.LuaManager$GlobalObject", methodName = "reloadLuaFile")
public final class PatchLuaFile {
    private PatchLuaFile() {}

    @Patch.OnEnter
    public static void enter(@Patch.Argument(0) String path) {
        Relocate.beforeLuaFile(path);
    }
}
