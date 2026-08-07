# Third-party code

## V5Loader — native pathfinder

`src/client/kotlin/com/chattriggers/ctjs/api/world/pathfinding/` and
`src/client/resources/assets/v5/natives/` come from
[V5Loader](https://github.com/V5-Client/V5Loader), which is licensed
**GPL-3.0**. The native binaries are theirs, built from the C++ in that
repository's `NativeSrc/`.

Because that code is incorporated here, this project is distributed under
**GPL-3.0-or-later** rather than its original MIT terms.

The package name is kept as upstream on purpose: JNI resolves a native symbol
from the declaring class's fully-qualified name, so the prebuilt library only
binds to `com.chattriggers.ctjs.api.world.pathfinding.NativePathfinderJNI`.
Renaming the package would require rebuilding the C++ for the new name.

Trimmed to what the pathfinder needs — `PathManager`, the per-server managers
and the ChatTriggers packet triggers were left behind, and `Swift` reduced to
its shared state, since this mod already owns its own tick loop and packet
mixin. Those parts are wired in `dev.hinekora.route.NativePath`.
