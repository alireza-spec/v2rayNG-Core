# Third-party notices

## Aether core (WARP)

SilcoNG bundles the Aether core as a separate, unmodified executable
(`libaether.so` in the APK's native libraries, extracted at install
time by legacy packaging) and runs it as a child process for WARP.

- Project: Aether by CluvexStudio
- Version: v2.5.0
- License: GNU Affero General Public License v3.0 (AGPL-3.0),
  full text in `licenses/AGPL-3.0-Aether.txt`
- Source code: https://github.com/CluvexStudio/Aether/tree/v2.5.0
- Release: https://github.com/CluvexStudio/Aether/releases/tag/v2.5.0

The corresponding source code for the bundled binary is the upstream
repository at the v2.5.0 tag above; SilcoNG does not modify Aether.
At build time `scripts/fetch-aether.sh` downloads the official
Android archives, verifies each against the SHA-256 published with
the release, and installs only the `aether` executable. There is no
upstream 32-bit x86 Android binary, so the x86 build ships without
Aether and uses the built-in WireGuard/MASQUE fallback.

The Aether integration (settings, validation, CLI argument mapping,
endpoint-scan parsing) follows the approach of Veloce
(https://github.com/frank-vpl/Veloce, GPL-3.0), reimplemented for
SilcoNG's architecture.
